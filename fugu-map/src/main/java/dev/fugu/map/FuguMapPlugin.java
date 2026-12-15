package dev.fugu.map;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.api.map.FuguIdentityLookupService;
import dev.fugu.api.map.JukeboxMapSnapshotSpi;
import dev.fugu.api.map.MapActorMotionListener;
import dev.fugu.api.map.MapEventProvider;
import dev.fugu.api.party.PartyService;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.map.chat.LocalChatRelayEvent;
import dev.fugu.map.chat.MapChatBridgePort;
import dev.fugu.map.chat.McChatFallbackListener;
import dev.fugu.map.chat.WebChatRelayService;
import dev.fugu.map.command.MapCommand;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.protocol.MapStateCodec;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import dev.fugu.map.db.MapDatabase;
import dev.fugu.map.death.DeathTrackingService;
import dev.fugu.map.event.MapEventAggregator;
import dev.fugu.map.gateway.GatewayPayloadCodec;
import dev.fugu.map.gateway.InternalGatewayServer;
import dev.fugu.map.gateway.PaperGatewayRpc;
import dev.fugu.map.mesh.ChunkMeshScheduler;
import dev.fugu.map.net.MapCompanionBridge;
import dev.fugu.map.party.FuguPartyManager;
import dev.fugu.map.party.PartyCommand;
import dev.fugu.map.pin.MapPinService;
import dev.fugu.map.visibility.PlayerVisibilityTracker;
import dev.fugu.map.whisper.UnifiedWhisperService;
import dev.fugu.map.whisper.WebViewerRegistry;
import dev.fugu.map.whisper.WhisperCommandRegistrar;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import java.util.HexFormat;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * FuguMap plugin entry point (B-242b): wires config/DB/party/pins/events (band 2), death
 * tracking/mesher/visibility (band 3), the internal gateway stream, the companion bridge,
 * unified whispers and {@code /map} (this band), resolves soft dependencies through the
 * ServicesManager, registers {@link PartyService} / {@link DeathLifecycleSpi} /
 * {@link MapActorMotionListener}, runs the 10 Hz / 1 Hz periodic tasks, and shuts everything
 * down cleanly in {@link #onDisable()}.
 */
public final class FuguMapPlugin extends JavaPlugin implements Listener {

    /** FQCN of the optional DiscordHub chat SPI (looked up by name only; see E-P1-05). */
    private static final String MAP_CHAT_SPI_CLASS_NAME = "dev.fugu.api.map.MapChatBridgeSpi";
    /** Permission required to change coordinate visibility via FMW1 SET_VISIBILITY. */
    public static final String COORDS_VISIBILITY_PERMISSION = "fugu.coords.visibility";
    /** FMA2 v2 authoritative metadata bit (bit 15 fixed ON; pose flags occupy bits 0..7). */
    public static final int AUTH_META_V2 = 0x8000;
    /**
     * FULL_SYNC payload format version: v3 adds event {@code title} / {@code startsAtMs} /
     * {@code expiresAtMs} to Section 4 (must match the gateway-side FullSyncDecoder exactly).
     */
    static final int FULL_SYNC_FORMAT_VERSION = 3;
    /** Initial-scan radius (chunks) around each mapped world's spawn point. */
    static final int INITIAL_SCAN_SPAWN_RADIUS_CHUNKS = 4;
    /** Initial-scan radius (chunks) around each online player in a mapped world. */
    static final int INITIAL_SCAN_PLAYER_RADIUS_CHUNKS = 2;

    /** A world + chunk coordinate (spawn point or online-player position, pre-scan). */
    record WorldChunkRef(String worldName, int chunkX, int chunkZ) {
    }

    /** One queued initial-scan request for {@code ChunkMeshScheduler.beginInitialScan}. */
    record InitialScanTarget(String worldName, int chunkX, int chunkZ, int radiusChunks) {
    }

    private volatile FuguMapConfig config;
    private volatile MapDatabase database;
    private volatile FuguPartyManager partyManager;
    private volatile MapPinService pinService;
    private volatile MapEventAggregator eventAggregator;
    private volatile DeathTrackingService deathService;
    private volatile ChunkMeshScheduler meshScheduler;
    private volatile PlayerVisibilityTracker visibilityTracker;
    private volatile InternalGatewayServer gatewayServer;
    private volatile MapCompanionBridge companionBridge;

    private volatile UnifiedWhisperService whisperService;
    private final WebViewerRegistry webViewers = new WebViewerRegistry();
    private final List<BukkitTask> tasks = new ArrayList<>();
    private final Set<String> registeredEventProviders = ConcurrentHashMap.newKeySet();
    private volatile FuguIdentityLookupService.IdentityRevocationListener identityRevocationListener;
    private volatile CoordinateShareService.CoordinateSharedListener coordinateSharedListener;
    private volatile CoordinateShareService.VisibilityChangeListener visibilityFullSyncListener;
    private volatile PartyService.PartyChangeListener partyFullSyncListener;
    private volatile CustomBlockMapQuerySpi customBlockSpi;
    private volatile WebChatRelayService webChatRelayService;
    private volatile MapChatBridgePort attachedMapChatBridgePort;
    private volatile Consumer<LocalChatRelayEvent> mapChatRelayListener;
    private volatile BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> mapEmojiCatalogListener;
    private volatile McChatFallbackListener mcChatFallbackListener;
    /** Cached chat-SPI class presence: 0=unknown, 1=present, -1=absent (warned once). */
    private volatile int mapChatSpiPresenceState;

    private final Map<UUID, String> lastGatewayActorState = new ConcurrentHashMap<>();
    private volatile long lastGatewayActorSendMs;
    private final AtomicBoolean fullSyncPending = new AtomicBoolean(false);

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onLoad() {
        // Whisper commands get priority via LifecycleEvents.COMMANDS; the service's ports are
        // late-bound to fields filled in onEnable, so registration here is safe.
        this.whisperService = new UnifiedWhisperService(
                new UnifiedWhisperService.McPlayerDirectory() {
                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByName(String name) {
                        if (name == null) {
                            return Optional.empty();
                        }
                        return callOnMainThread(() -> {
                            for (Player player : Bukkit.getOnlinePlayers()) {
                                if (player.getName().equalsIgnoreCase(name)) {
                                    return Optional.of(new UnifiedWhisperService.McUser(
                                            player.getUniqueId(), player.getName()));
                                }
                            }
                            return Optional.empty();
                        }, Optional.empty());
                    }

                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByUuid(UUID uuid) {
                        return callOnMainThread(() -> {
                            Player player = uuid == null ? null : Bukkit.getPlayer(uuid);
                            return player == null ? Optional.empty()
                                    : Optional.of(new UnifiedWhisperService.McUser(
                                            player.getUniqueId(), player.getName()));
                        }, Optional.empty());
                    }
                },
                (playerUuid, message) -> callOnMainThread(() -> {
                    Player player = Bukkit.getPlayer(playerUuid);
                    if (player != null) {
                        player.sendMessage(message);
                    }
                    return null;
                }, null),
                (targetUuid, fromName, message) -> {
                    InternalGatewayServer gateway = gatewayServer;
                    return gateway != null && gateway.isEstablished()
                            && gateway.pushWebWhisper(fromName, targetUuid, message);
                },
                webViewers,
                uuid -> callOnMainThread(() -> {
                    FuguIdentityLookupService identity = loadService(FuguIdentityLookupService.class);
                    return identity != null && uuid != null && identity.isMinecraftBanned(uuid);
                }, false),
                // E-P2-07: mute probing marshals to the main thread exactly like the BAN probe,
                // and only ever consults the listener-attached bridge port (E-P1-06).
                uuid -> callOnMainThread(() -> {
                    MapChatBridgePort port = currentMapChatBridgePort();
                    return port != null && uuid != null && port.isMutedForChat(uuid);
                }, false));
        new WhisperCommandRegistrar(whisperService, this::onlinePlayerNames).register(this);
        // NOTE: /map and /party PluginCommands are bound in onEnable (after all services
        // exist). Paper does not expose plugin.yml commands during onLoad, so any
        // getCommand/registerCommand call here would double-register and bypass permissions.
    }

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
        } catch (RuntimeException ex) {
            getLogger().warning("saveDefaultConfig failed: " + ex.getMessage());
        }
        this.config = FuguMapConfig.fromConfig(getConfig());
        Path dataDir = getDataFolder().toPath();
        try {
            database = new MapDatabase(dataDir.resolve("map.db"));
            partyManager = new FuguPartyManager(database);
            pinService = new MapPinService(database, partyManager, this::currentConfig);
            eventAggregator = new MapEventAggregator(database, this::currentConfig);
        } catch (RuntimeException ex) {
            getLogger().severe("FuguMap database init failed (fail-closed): " + ex.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        partyFullSyncListener = (partyId, affectedPlayers) -> scheduleGatewayFullSync();
        partyManager.addListener(partyFullSyncListener);

        visibilityTracker = new PlayerVisibilityTracker(this::currentConfig, partyManager, this::coordService);
        visibilityTracker.setExtraViewerUuidsSupplier(webViewers::allViewerUuids);
        // POV/navigation revocation is a visibility-grant loss, NOT an identity revocation:
        // it must never use the REVOCATION op (reserved for OAuth/identity disconnects).
        // The gateway push goes to every affected viewer; nav resync + chat notice only
        // go to viewers whose navigation was actually cancelled (navCancelled).
        visibilityTracker.setRevocationCallback(new PlayerVisibilityTracker.RevocationCallback() {
            @Override
            public void onPovOrNavRevoked(UUID viewerUuid, UUID targetUuid, String reason) {
                onPovOrNavRevoked(viewerUuid, targetUuid, reason, false);
            }

            @Override
            public void onPovOrNavRevoked(UUID viewerUuid, UUID targetUuid, String reason, boolean navCancelled) {
                callOnMainThread(() -> {
                    dispatchPovOrNavRevoked(
                            () -> {
                                InternalGatewayServer gateway = gatewayServer;
                                if (gateway != null) {
                                    gateway.pushPovRevoked(viewerUuid, targetUuid,
                                            reason == null ? "" : reason, System.currentTimeMillis());
                                }
                            },
                            () -> {
                                MapCompanionBridge bridge = companionBridge;
                                if (bridge != null) {
                                    bridge.sendNavState(viewerUuid);
                                }
                            },
                            () -> {
                                Player viewer = viewerUuid == null ? null : Bukkit.getPlayer(viewerUuid);
                                if (viewer != null && viewer.isOnline()) {
                                    viewer.sendMessage(Component.text(
                                            "ナビゲーションは権限の変更により解除されました。"));
                                }
                            },
                            navCancelled);
                    scheduleGatewayFullSync();
                    return null;
                }, null);
            }
        });
        visibilityTracker.start(this);

        deathService = new DeathTrackingService(this, database);
        getServer().getPluginManager().registerEvents(deathService, this);
        deathService.start();

        meshScheduler = new ChunkMeshScheduler(this, database, this::currentConfig);
        getServer().getPluginManager().registerEvents(meshScheduler, this);
        meshScheduler.start();

        getServer().getPluginManager().registerEvents(this, this);

        // MC -> Web chat fallback: active only while no chat bridge port is listener-attached;
        // the listener re-checks per event (attached port identity only, E-P1-06) so hub
        // hot-plug disables it instantly and duplicate delivery stays at zero.
        mcChatFallbackListener = new McChatFallbackListener(
                this::currentMapChatBridgePort, gatewayChatPusher(), System::currentTimeMillis);
        getServer().getPluginManager().registerEvents(mcChatFallbackListener, this);

        // Companion bridge ports delegate to the band-2/3 services above.
        companionBridge = new MapCompanionBridge(this, new MapCompanionBridge.MessageSink() {
            @Override
            public void send(UUID playerUuid, String channel, byte[] payload) {
                Player player = Bukkit.getPlayer(playerUuid);
                if (player != null && player.isOnline()) {
                    player.sendPluginMessage(FuguMapPlugin.this, channel, payload);
                }
            }

            @Override
            public boolean canReceive(UUID playerUuid) {
                Player player = Bukkit.getPlayer(playerUuid);
                return player != null && player.isOnline();
            }

            @Override
            public boolean hasUsePermission(UUID playerUuid) {
                Player player = Bukkit.getPlayer(playerUuid);
                return player != null && player.hasPermission("fugumap.use");
            }

            @Override
            public boolean hasCoordsVisibilityPermission(UUID playerUuid) {
                Player player = Bukkit.getPlayer(playerUuid);
                return player != null && player.hasPermission(COORDS_VISIBILITY_PERMISSION);
            }

            @Override
            public Collection<UUID> onlinePlayers() {
                List<UUID> out = new ArrayList<>();
                for (Player player : Bukkit.getOnlinePlayers()) {
                    out.add(player.getUniqueId());
                }
                return out;
            }
        }, this::currentConfig, visibilityPort(), pinPort(), partyPort(), deathPort(), meshPort(), eventPort());
        companionBridge.registerChannels();
        meshScheduler.addTileUpdateListener(tile -> {
            // Mesher workers are asynchronous: relay every tile broadcast to the main thread.
            if (isEnabled()) {
                getServer().getScheduler().runTask(this, () -> {
                    MapCompanionBridge bridge = companionBridge;
                    if (bridge != null) {
                        bridge.broadcastTilePayload(tile.world(), tile.tilePayloadBytes());
                    }
                });
            }
        });
        meshScheduler.addMeshUpdateListener(update -> {
            InternalGatewayServer gateway = gatewayServer;
            if (gateway != null) {
                gateway.pushMeshDelta(update.world(), update.fm3dBytes());
            }
        });

        // Internal gateway stream (8790 loopback, bidirectional HMAC + FULL_SYNC).
        try {
            gatewayServer = createGatewayServer(config);
            gatewayServer.start();
        } catch (IllegalStateException ex) {
            getLogger().severe("FuguMap gateway refused to start (fail-closed): " + ex.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            shutdownRuntime();
            return;
        } catch (IOException ex) {
            getLogger().severe("FuguMap gateway bind failed: " + ex.getMessage());
            gatewayServer = null;
        }

        refreshSoftDependencies();

        // Public SPI registrations.
        var services = getServer().getServicesManager();
        services.register(PartyService.class, partyManager, this, ServicePriority.Normal);
        services.register(DeathLifecycleSpi.class, deathService, this, ServicePriority.Normal);
        services.register(MapActorMotionListener.class, this::forwardActorMotion, this, ServicePriority.Normal);

        // PluginCommands exist only after onEnable begins; bind executors now that every
        // service above is initialized (plugin.yml declares both commands).
        PluginCommand mapCmd = getCommand("map");
        if (mapCmd != null) {
            MapCommand mapCommand = mapCommand();
            mapCmd.setExecutor(mapCommand);
            mapCmd.setTabCompleter(mapCommand);
        } else {
            getLogger().warning("plugin.yml に map コマンド宣言がありません");
        }
        PluginCommand partyCmd = getCommand("party");
        if (partyCmd != null) {
            PartyCommand partyCommand = new PartyCommand(partyManager);
            partyCmd.setExecutor(partyCommand);
            partyCmd.setTabCompleter(partyCommand);
        } else {
            getLogger().warning("plugin.yml に party コマンド宣言がありません");
        }

        // 10-minute WAL checkpoint (12,000 ticks), cancelled with the other tasks on disable.
        tasks.add(getServer().getScheduler().runTaskTimerAsynchronously(this, () -> {
            MapDatabase db = database;
            if (db != null) {
                try {
                    db.checkpointWal();
                } catch (RuntimeException ex) {
                    getLogger().warning("WAL checkpoint failed: " + ex.getMessage());
                }
            }
        }, 12_000L, 12_000L));

        long now = System.currentTimeMillis();
        // 10 Hz (2 ticks): navigation tick, companion actor deltas, gateway actor deltas.
        tasks.add(getServer().getScheduler().runTaskTimer(this, () -> {
            long tickNow = System.currentTimeMillis();
            PlayerVisibilityTracker tracker = visibilityTracker;
            if (tracker != null) {
                tracker.tickNavigation();
            }
            MapCompanionBridge bridge = companionBridge;
            if (bridge != null) {
                bridge.tickActorDeltas(onlinePlayerUuids(), tickNow);
            }
            publishGatewayActorDelta(tickNow);
        }, 2L, 2L));
        // 1 Hz: party/nav resync (change-only inside the bridge) + soft-dependency refresh.
        tasks.add(getServer().getScheduler().runTaskTimer(this, () -> {
            MapCompanionBridge bridge = companionBridge;
            if (bridge != null) {
                for (UUID uuid : onlinePlayerUuids()) {
                    bridge.sendPartySync(uuid);
                    bridge.sendNavState(uuid);
                }
            }
            refreshSoftDependencies();
        }, 20L, 20L));
        lastGatewayActorSendMs = now;
        getLogger().info("FuguMap enabled (gateway=" + (gatewayServer != null && gatewayServer.isRunning()) + ")");
    }

    @Override
    public void onDisable() {
        shutdownRuntime();
        try {
            getServer().getServicesManager().unregisterAll(this);
        } catch (RuntimeException ex) {
            getLogger().warning("unregisterAll failed: " + ex.getMessage());
        }
    }

    private void shutdownRuntime() {
        for (BukkitTask task : tasks) {
            try {
                task.cancel();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        tasks.clear();
        detachMapChatBridgePort();
        McChatFallbackListener fallbackListener = mcChatFallbackListener;
        mcChatFallbackListener = null;
        if (fallbackListener != null) {
            try {
                HandlerList.unregisterAll(fallbackListener);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        webChatRelayService = null;
        MapCompanionBridge bridge = companionBridge;
        companionBridge = null;
        if (bridge != null) {
            bridge.unregisterChannels();
        }
        InternalGatewayServer gateway = gatewayServer;
        gatewayServer = null;
        if (gateway != null) {
            gateway.close();
        }
        FuguIdentityLookupService identity = loadService(FuguIdentityLookupService.class);
        if (identity != null && identityRevocationListener != null) {
            try {
                identity.removeRevocationListener(identityRevocationListener);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        CoordinateShareService coord = coordService();
        if (coord != null) {
            try {
                if (coordinateSharedListener != null) {
                    coord.removeCoordinateSharedListener(coordinateSharedListener);
                }
                if (visibilityFullSyncListener != null) {
                    coord.removeVisibilityChangeListener(visibilityFullSyncListener);
                }
                coord.setMappedWorldFilter(null);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        FuguPartyManager parties = partyManager;
        if (parties != null && partyFullSyncListener != null) {
            try {
                parties.removeListener(partyFullSyncListener);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        ChunkMeshScheduler mesher = meshScheduler;
        meshScheduler = null;
        if (mesher != null) {
            try {
                mesher.detachCustomBlockSpi();
            } catch (RuntimeException ignored) {
                // best effort
            }
            try {
                mesher.stop();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        DeathTrackingService deaths = deathService;
        deathService = null;
        if (deaths != null) {
            try {
                deaths.stop();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        PlayerVisibilityTracker tracker = visibilityTracker;
        visibilityTracker = null;
        if (tracker != null) {
            try {
                tracker.detachCoordinateShareService();
            } catch (RuntimeException ignored) {
                // best effort
            }
            try {
                tracker.stop();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        MapDatabase db = database;
        database = null;
        if (db != null) {
            try {
                db.close();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        webViewers.clear();
        identityRevocationListener = null;
        coordinateSharedListener = null;
        visibilityFullSyncListener = null;
        partyFullSyncListener = null;
        customBlockSpi = null;
        registeredEventProviders.clear();
        lastGatewayActorState.clear();
        fullSyncPending.set(false);
    }

    // ------------------------------------------------------------------ config / gateway wiring

    private FuguMapConfig currentConfig() {
        FuguMapConfig local = config;
        return local == null ? FuguMapConfig.defaults() : local;
    }

    /**
     * Fail-closed main-thread marshaller for gateway socket threads: direct execution on the
     * primary thread, otherwise a bounded (3s) sync call; any failure logs and yields the
     * fallback instead of touching Bukkit off-thread.
     */
    <T> T callOnMainThread(Callable<T> task, T fallback) {
        java.util.Objects.requireNonNull(task, "task");
        if (Bukkit.isPrimaryThread()) {
            try {
                T result = task.call();
                return result == null ? fallback : result;
            } catch (Exception ex) {
                getLogger().warning("main-thread task failed: " + ex.getMessage());
                return fallback;
            }
        }
        if (!isEnabled()) {
            getLogger().warning("main-thread task rejected: plugin is disabled");
            return fallback;
        }
        try {
            T result = getServer().getScheduler().callSyncMethod(this, task).get(3, TimeUnit.SECONDS);
            return result == null ? fallback : result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            getLogger().warning("main-thread task interrupted, using fallback");
            return fallback;
        } catch (Exception ex) {
            getLogger().warning("main-thread task failed/timed out, using fallback: " + ex.getMessage());
            return fallback;
        }
    }

    private InternalGatewayServer createGatewayServer(FuguMapConfig cfg) {
        Path secretFile = getDataFolder().toPath().resolve(cfg.gatewaySecretFile());
        WebChatRelayService relay = webChatRelayService();
        PaperGatewayRpc rpc = new PaperGatewayRpc(
                () -> loadService(FuguIdentityLookupService.class),
                () -> loadService(JukeboxMapSnapshotSpi.class),
                whisperService, webViewers, null, System::currentTimeMillis,
                this::currentConfig, () -> visibilityTracker, this::callOnMainThread,
                uuid -> callOnMainThread(() -> Bukkit.getPlayer(uuid) != null, false),
                relay::send,
                this::currentMapChatBridgePort);
        InternalGatewayServer server = new InternalGatewayServer(secretFile, cfg.production(), cfg.deploymentId(),
                cfg.gatewayHost(), cfg.gatewayInternalPort(), this::buildFullSyncPayload, rpc);
        server.setOnDisconnect(() -> webViewers.clear());
        // On (re)establish, push the current emoji catalog so a reconnecting gateway (which
        // already received FULL_SYNC) also learns the latest catalog without waiting for the
        // next hub-side catalog update, and kick off the initial chunk-mesh scan so the web
        // map immediately has terrain around spawns/players (previously never triggered).
        server.setOnEstablished(() -> {
            pushCurrentEmojiCatalog(server);
            triggerInitialMeshScanOnMainThread();
        });
        return server;
    }

    /** Lazily creates the single web-chat relay (rate-limit buckets survive gateway restarts). */
    private WebChatRelayService webChatRelayService() {
        WebChatRelayService existing = webChatRelayService;
        if (existing != null) {
            return existing;
        }
        WebChatRelayService created = new WebChatRelayService(
                this::currentMapChatBridgePort,
                component -> Bukkit.broadcast(component),
                gatewayChatPusher(),
                uuid -> callOnMainThread(() -> {
                    FuguIdentityLookupService identity = loadService(FuguIdentityLookupService.class);
                    return identity != null && uuid != null && identity.isMinecraftBanned(uuid);
                }, false),
                // E-P2-07: mute probing marshals to the main thread exactly like the BAN probe,
                // and only ever consults the listener-attached bridge port (E-P1-06).
                uuid -> callOnMainThread(() -> {
                    MapChatBridgePort port = currentMapChatBridgePort();
                    return port != null && uuid != null && port.isMutedForChat(uuid);
                }, false));
        webChatRelayService = created;
        return created;
    }

    private WebChatRelayService.GatewayChatPusher gatewayChatPusher() {
        return (source, senderName, message, timestampMs) -> {
            InternalGatewayServer gateway = gatewayServer;
            return gateway != null && gateway.pushChatBroadcast(source, senderName, message, timestampMs);
        };
    }

    private void pushCurrentEmojiCatalog(InternalGatewayServer server) {
        if (server == null) {
            return;
        }
        MapChatBridgePort port = currentMapChatBridgePort();
        if (port == null) {
            return;
        }
        pushEmojiCatalogNow(server, port);
    }

    private void pushEmojiCatalogNow(InternalGatewayServer server, MapChatBridgePort port) {
        try {
            server.pushEmojiCatalog(port.emojiCatalogVersion(), port.snapshotAllEmojis());
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("emoji catalog initial push failed: " + ex.getMessage());
        }
    }

    /**
     * Schedules the initial chunk-mesh scan on the main thread (the gateway-established
     * callback runs on the socket thread and must never touch Bukkit directly).
     */
    private void triggerInitialMeshScanOnMainThread() {
        try {
            getServer().getScheduler().runTask(this, this::triggerInitialMeshScan);
        } catch (RuntimeException | LinkageError ex) {
            try {
                getLogger().warning("initial mesh scan scheduling failed: " + ex.getMessage());
            } catch (RuntimeException | LinkageError ignored) {
                // best effort (plugin may already be disabled)
            }
        }
    }

    private void triggerInitialMeshScan() {
        ChunkMeshScheduler mesher = meshScheduler;
        if (mesher == null) {
            return;
        }
        List<InitialScanTarget> targets;
        try {
            FuguMapConfig cfg = currentConfig();
            List<WorldChunkRef> spawnChunks = new ArrayList<>();
            for (String worldName : cfg.mappedWorlds()) {
                if (worldName == null) {
                    continue;
                }
                World world = getServer().getWorld(worldName);
                if (world == null) {
                    continue;
                }
                Location spawn = world.getSpawnLocation();
                if (spawn == null) {
                    continue;
                }
                spawnChunks.add(new WorldChunkRef(worldName, spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4));
            }
            List<WorldChunkRef> playerChunks = new ArrayList<>();
            for (Player player : getServer().getOnlinePlayers()) {
                if (player == null) {
                    continue;
                }
                Location location = player.getLocation();
                if (location == null || location.getWorld() == null) {
                    continue;
                }
                playerChunks.add(new WorldChunkRef(location.getWorld().getName(),
                        location.getBlockX() >> 4, location.getBlockZ() >> 4));
            }
            targets = initialMeshScanTargets(cfg.mappedWorlds(), spawnChunks, playerChunks);
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("initial mesh scan target collection failed: " + ex.getMessage());
            return;
        }
        for (InitialScanTarget target : targets) {
            try {
                // The scheduler itself re-checks the mapped-world allowlist and only queues
                // already-generated chunks (isChunkGenerated), so ungenerated/restricted
                // chunks can never be forced/generated from here.
                mesher.beginInitialScan(target.worldName(), target.chunkX(), target.chunkZ(),
                        target.radiusChunks());
            } catch (RuntimeException | LinkageError ex) {
                getLogger().warning("initial mesh scan failed for " + target.worldName()
                        + ": " + ex.getMessage());
            }
        }
    }

    /**
     * Pure target extraction for the initial mesh scan (unit-testable without a live server):
     * spawn chunks (radius {@link #INITIAL_SCAN_SPAWN_RADIUS_CHUNKS}) and online-player chunks
     * (radius {@link #INITIAL_SCAN_PLAYER_RADIUS_CHUNKS}), restricted to mapped worlds only.
     * Null collections/entries are skipped; an empty mapped set yields no targets.
     */
    static List<InitialScanTarget> initialMeshScanTargets(Collection<String> mappedWorlds,
            Collection<WorldChunkRef> spawnChunks, Collection<WorldChunkRef> onlinePlayerChunks) {
        Set<String> mapped = mappedWorlds == null ? Set.of() : new LinkedHashSet<>(mappedWorlds);
        List<InitialScanTarget> out = new ArrayList<>();
        if (spawnChunks != null) {
            for (WorldChunkRef ref : spawnChunks) {
                if (ref == null || ref.worldName() == null || !mapped.contains(ref.worldName())) {
                    continue;
                }
                out.add(new InitialScanTarget(ref.worldName(), ref.chunkX(), ref.chunkZ(),
                        INITIAL_SCAN_SPAWN_RADIUS_CHUNKS));
            }
        }
        if (onlinePlayerChunks != null) {
            for (WorldChunkRef ref : onlinePlayerChunks) {
                if (ref == null || ref.worldName() == null || !mapped.contains(ref.worldName())) {
                    continue;
                }
                out.add(new InitialScanTarget(ref.worldName(), ref.chunkX(), ref.chunkZ(),
                        INITIAL_SCAN_PLAYER_RADIUS_CHUNKS));
            }
        }
        return List.copyOf(out);
    }

    /** Reloads config, refreshes soft dependencies and restart cycles the gateway stream. */
    public void reloadMap() {
        reloadConfig();
        FuguMapConfig next = FuguMapConfig.fromConfig(getConfig());
        config = next;
        InternalGatewayServer old = gatewayServer;
        if (old != null) {
            old.close();
            gatewayServer = null;
        }
        // E-P2-06: the old gateway is gone (its disconnect callback only fires when a peer was
        // connected), so drop any stale viewer registrations explicitly — the new gateway
        // re-syncs the live viewer set.
        webViewers.clear();
        try {
            gatewayServer = createGatewayServer(next);
            gatewayServer.start();
        } catch (IllegalStateException ex) {
            getLogger().severe("gateway restart refused (fail-closed): " + ex.getMessage());
            gatewayServer = null;
        } catch (IOException ex) {
            getLogger().severe("gateway restart bind failed: " + ex.getMessage());
            gatewayServer = null;
        }
        refreshSoftDependencies();
    }

    private byte[] buildFullSyncPayload() {
        // Called from the gateway socket thread: marshal to the main thread (fail-closed empty).
        return callOnMainThread(this::buildFullSyncPayloadOnMainThread, new byte[0]);
    }

    private byte[] buildFullSyncPayloadOnMainThread() {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(FULL_SYNC_FORMAT_VERSION); // v3: authoritative actors + dailySaltHex + event title/period
            PlayerVisibilityTracker tracker = visibilityTracker;
            writeUtf8(dos, tracker == null ? "" : dailySaltHex(tracker.currentDailySalt()));
            // Section 1: authoritative actors (no per-viewer SELF-union projection).
            List<PlayerVisibilityTracker.AuthoritativeActorState> actors =
                    tracker == null ? List.of() : tracker.snapshotAuthoritativeActors();
            if (actors == null) {
                actors = List.of();
            }
            dos.writeInt(actors.size());
            for (PlayerVisibilityTracker.AuthoritativeActorState s : actors) {
                writeUuid(dos, s.playerUuid());
                writeUtf8(dos, s.name());
                writeUtf8(dos, s.rawWorldName());
                dos.writeByte(s.mappedWorld() ? 1 : 0);
                writeUtf8(dos, s.visibility() == null ? "" : s.visibility().name());
                dos.writeByte(s.invisible() ? 1 : 0);
                dos.writeByte(s.spectator() ? 1 : 0);
                if (s.mappedWorld()) {
                    dos.writeDouble(s.x());
                    dos.writeDouble(s.y());
                    dos.writeDouble(s.z());
                    dos.writeFloat(s.yaw());
                    dos.writeFloat(s.pitch());
                } else {
                    // Restricted world: coordinates/angles never leave Paper.
                    dos.writeDouble(0d);
                    dos.writeDouble(0d);
                    dos.writeDouble(0d);
                    dos.writeFloat(0f);
                    dos.writeFloat(0f);
                }
            }
            // Section 2: parties.
            FuguPartyManager parties = partyManager;
            List<PartyService.PartySnapshot> snapshots = parties == null ? List.of() : parties.allParties();
            dos.writeInt(snapshots.size());
            for (PartyService.PartySnapshot snapshot : snapshots) {
                writeUuid(dos, snapshot.partyId());
                writeUuid(dos, snapshot.leaderUuid());
                dos.writeInt(snapshot.members().size());
                for (PartyService.PartyMember member : snapshot.members()) {
                    writeUuid(dos, member.playerUuid());
                }
                dos.writeLong(snapshot.createdAtMs());
            }
            // Section 3: jukebox sessions (mapped worlds only).
            JukeboxMapSnapshotSpi jukebox = loadService(JukeboxMapSnapshotSpi.class);
            List<JukeboxMapSnapshotSpi.JukeboxSessionSnapshot> sessions =
                    jukebox == null ? List.of() : jukebox.snapshotActiveSessions();
            List<JukeboxMapSnapshotSpi.JukeboxSessionSnapshot> mappedSessions = new ArrayList<>();
            for (JukeboxMapSnapshotSpi.JukeboxSessionSnapshot s : sessions) {
                if (s != null && currentConfig().isMappedWorld(s.worldName())) {
                    mappedSessions.add(s);
                }
            }
            dos.writeInt(mappedSessions.size());
            for (JukeboxMapSnapshotSpi.JukeboxSessionSnapshot s : mappedSessions) {
                writeUtf8(dos, s.sessionId());
                writeUuid(dos, s.ownerUuid());
                writeUtf8(dos, s.mode().name());
                writeUtf8(dos, s.worldName());
                dos.writeDouble(s.x());
                dos.writeDouble(s.y());
                dos.writeDouble(s.z());
            }
            // Section 4: events (explicit world + visibility; hidden coordinates zeroed).
            MapEventAggregator aggregator = eventAggregator;
            List<MapEventProvider.MapEventMarker> events =
                    aggregator == null ? List.of() : aggregator.snapshotAll(System.currentTimeMillis());
            writeFullSyncEventsSection(dos, events);
            // Section 5: chunk revisions (opaque "world:cx:cz" keys -> revision).
            MapDatabase db = database;
            Map<String, Long> revisions = db == null ? Map.of() : db.loadAllChunkRevisions();
            dos.writeInt(revisions.size());
            for (Map.Entry<String, Long> e : revisions.entrySet()) {
                writeUtf8(dos, e.getKey());
                dos.writeLong(e.getValue());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("FULL_SYNC payload build failed", ex);
        }
    }

    /**
     * FULL_SYNC Section 4 (events) writer, v3 field order — must match the gateway-side
     * FullSyncDecoder exactly: count, then per event {@code eventId, category, title, worldName,
     * locationVisible(1B), x, y, z (zeroed when hidden), radius, startsAtMs, expiresAtMs}.
     * Extracted as a pure static so the wire format is unit-testable without a live server.
     */
    static void writeFullSyncEventsSection(DataOutputStream dos,
            List<MapEventProvider.MapEventMarker> events) throws IOException {
        List<MapEventProvider.MapEventMarker> safe = events == null ? List.of() : events;
        dos.writeInt(safe.size());
        for (MapEventProvider.MapEventMarker e : safe) {
            writeUtf8(dos, e.eventId());
            writeUtf8(dos, e.category().name());
            writeUtf8(dos, e.title());
            writeUtf8(dos, e.worldName());
            dos.writeByte(e.locationVisible() ? 1 : 0);
            if (e.locationVisible()) {
                dos.writeDouble(e.x());
                dos.writeDouble(e.y());
                dos.writeDouble(e.z());
            } else {
                dos.writeDouble(0d);
                dos.writeDouble(0d);
                dos.writeDouble(0d);
            }
            dos.writeDouble(e.radius());
            dos.writeLong(e.startsAtMs());
            dos.writeLong(e.expiresAtMs());
        }
    }

    private static String dailySaltHex(byte[] salt) {
        return salt == null ? "" : HexFormat.of().formatHex(salt);
    }

    // ------------------------------------------------------------------ soft dependencies

    private <T> T loadService(Class<T> type) {
        try {
            return getServer().getServicesManager().load(type);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private CoordinateShareService coordService() {
        return loadService(CoordinateShareService.class);
    }

    private void refreshSoftDependencies() {
        // MapEventProvider registrations (idempotent by providerId).
        MapEventAggregator aggregator = eventAggregator;
        if (aggregator != null) {
            try {
                for (RegisteredServiceProvider<MapEventProvider> registration
                        : getServer().getServicesManager().getRegistrations(MapEventProvider.class)) {
                    MapEventProvider provider = registration.getProvider();
                    if (provider != null && registeredEventProviders.add(provider.providerId())) {
                        aggregator.registerProvider(provider);
                    }
                }
            } catch (RuntimeException ex) {
                getLogger().fine("event provider refresh failed: " + ex.getMessage());
            }
        }
        // Custom block SPI -> mesher (single attach point; the scheduler dedups internally).
        CustomBlockMapQuerySpi spi = loadService(CustomBlockMapQuerySpi.class);
        if (spi != null && spi != customBlockSpi) {
            ChunkMeshScheduler mesher = meshScheduler;
            if (mesher != null) {
                try {
                    mesher.attachCustomBlockSpi(spi);
                } catch (RuntimeException ex) {
                    getLogger().warning("custom block attach failed: " + ex.getMessage());
                }
            }
            customBlockSpi = spi;
        }
        // Identity revocation -> gateway REVOCATION push (once).
        FuguIdentityLookupService identity = loadService(FuguIdentityLookupService.class);
        if (identity != null && identityRevocationListener == null) {
            identityRevocationListener = (mcUuid, discordId, reason, occurredAtMs) ->
                    callOnMainThread(() -> {
                        InternalGatewayServer gateway = gatewayServer;
                        if (gateway != null) {
                            gateway.pushRevocation(mcUuid.orElse(null), discordId.orElse(""),
                                    reason == null ? "" : reason.name(), occurredAtMs);
                        }
                        mcUuid.ifPresent(uuid -> {
                            MapCompanionBridge bridge = companionBridge;
                            if (bridge != null) {
                                bridge.sendNavState(uuid);
                            }
                        });
                        return null;
                    }, null);
            try {
                identity.addRevocationListener(identityRevocationListener);
            } catch (RuntimeException ex) {
                identityRevocationListener = null;
            }
        }
        // Coordinate share: mapped-world filter + tracker attach (deduped by the tracker)
        // + shared-coord pin listener (registered once).
        CoordinateShareService coord = coordService();
        if (coord != null) {
            try {
                coord.setMappedWorldFilter(world -> currentConfig().isMappedWorld(world));
            } catch (RuntimeException ex) {
                getLogger().warning("setMappedWorldFilter failed: " + ex.getMessage());
            }
            PlayerVisibilityTracker tracker = visibilityTracker;
            if (tracker != null) {
                tracker.attachCoordinateShareService(coord);
            }
            if (coordinateSharedListener == null) {
                coordinateSharedListener = (playerId, rawWorld, displayWorld, x, y, z, sharedAtMs) ->
                        callOnMainThread(() -> {
                            UUID uuid = parseUuidOrNull(playerId);
                            MapPinService pins = pinService;
                            if (uuid == null || pins == null) {
                                return null;
                            }
                            Player sharer = Bukkit.getPlayer(uuid);
                            String sharerName = sharer == null ? playerId : sharer.getName();
                            // Always the RAW world name: mapped-world checks and the HMAC
                            // obfuscator are defined over raw world names, never display names.
                            pins.recordSharedCoord(uuid, sharerName, rawWorld, x, y, z, sharedAtMs);
                            return null;
                        }, null);
                try {
                    coord.addCoordinateSharedListener(coordinateSharedListener);
                } catch (RuntimeException ex) {
                    coordinateSharedListener = null;
                    getLogger().warning("coordinate shared listener registration failed: " + ex.getMessage());
                }
            }
            if (visibilityFullSyncListener == null) {
                visibilityFullSyncListener = (playerId, before, after) -> scheduleGatewayFullSync();
                try {
                    coord.addVisibilityChangeListener(visibilityFullSyncListener);
                } catch (RuntimeException ex) {
                    visibilityFullSyncListener = null;
                    getLogger().warning("visibility full-sync listener registration failed: " + ex.getMessage());
                }
            }
        }
        // Chat/emoji bridge (DiscordHub): attach relay + catalog listeners exactly once per
        // bridge instance; while attached, the MC->Web fallback listener stays silent. The
        // ServiceRegister/Unregister handlers below attach/detach immediately on hub hot-plug;
        // this periodic refresh is the safety net.
        attachMapChatBridgePort(resolveMapChatBridgePort());
    }

    /**
     * One-time presence probe for the optional chat SPI class (E-P1-05): looked up by name with
     * {@code initialize=false} so an old FuguCore jar without the SPI only costs one warning —
     * the bridge class is never loaded in that case.
     */
    private boolean mapChatSpiClassPresent() {
        int state = mapChatSpiPresenceState;
        if (state != 0) {
            return state > 0;
        }
        boolean present;
        try {
            Class.forName(MAP_CHAT_SPI_CLASS_NAME, false, getClass().getClassLoader());
            present = true;
        } catch (ClassNotFoundException | RuntimeException | LinkageError ex) {
            present = false;
            getLogger().warning("chat bridge SPI class unavailable; web-chat fallback only: "
                    + ex.getMessage());
        }
        mapChatSpiPresenceState = present ? 1 : -1;
        return present;
    }

    /** Raw ServicesManager lookup of the chat SPI service as {@link Object} (no SPI type ref). */
    private Object loadMapChatSpiRawService() {
        if (!mapChatSpiClassPresent()) {
            return null;
        }
        try {
            Class<?> spiClass = Class.forName(MAP_CHAT_SPI_CLASS_NAME, false, getClass().getClassLoader());
            return getServer().getServicesManager().load(spiClass);
        } catch (ClassNotFoundException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Resolves the currently registered chat SPI service to its cached local bridge port. */
    private MapChatBridgePort resolveMapChatBridgePort() {
        if (!mapChatSpiClassPresent()) {
            return null;
        }
        try {
            return MapChatSpiBridge.resolve(loadMapChatSpiRawService());
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * The only port the relay, fallback listener, RPC emoji query and mute probes may see
     * (E-P1-06): the listener-attached bridge, and only while it is still the
     * ServicesManager-latest instance (bridge instances are cached per raw service, so identity
     * comparison is meaningful).
     */
    private MapChatBridgePort currentMapChatBridgePort() {
        MapChatBridgePort attached = attachedMapChatBridgePort;
        if (attached == null) {
            return null;
        }
        try {
            return resolveMapChatBridgePort() == attached ? attached : null;
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Immediate attach when the DiscordHub registers its chat bridge (no 1s polling window). */
    @EventHandler
    public void onMapChatServiceRegister(ServiceRegisterEvent event) {
        if (event == null || event.getProvider() == null || event.getProvider().getService() == null
                || !MAP_CHAT_SPI_CLASS_NAME.equals(event.getProvider().getService().getName())) {
            return;
        }
        attachMapChatBridgePort(resolveMapChatBridgePort());
    }

    /** Immediate detach when the DiscordHub unregisters its chat bridge (fallback resumes). */
    @EventHandler
    public void onMapChatServiceUnregister(ServiceUnregisterEvent event) {
        if (event == null || event.getProvider() == null || event.getProvider().getService() == null
                || !MAP_CHAT_SPI_CLASS_NAME.equals(event.getProvider().getService().getName())) {
            return;
        }
        detachMapChatBridgePort();
        // Attach a replacement provider immediately if one is already registered.
        attachMapChatBridgePort(resolveMapChatBridgePort());
    }

    private void attachMapChatBridgePort(MapChatBridgePort port) {
        if (port == attachedMapChatBridgePort) {
            return;
        }
        detachMapChatBridgePort();
        if (port == null) {
            return;
        }
        if (mapChatRelayListener == null) {
            mapChatRelayListener = event -> {
                if (event == null) {
                    return;
                }
                InternalGatewayServer gateway = gatewayServer;
                if (gateway != null) {
                    try {
                        gateway.pushChatBroadcast(event.source(), event.senderName(),
                                event.message(), event.timestampMs());
                    } catch (RuntimeException | LinkageError ex) {
                        getLogger().warning("chat relay gateway push failed: " + ex.getMessage());
                    }
                }
            };
        }
        if (mapEmojiCatalogListener == null) {
            mapEmojiCatalogListener = (catalogVersion, entries) -> {
                InternalGatewayServer gateway = gatewayServer;
                if (gateway != null) {
                    try {
                        gateway.pushEmojiCatalog(catalogVersion, entries);
                    } catch (RuntimeException | LinkageError ex) {
                        getLogger().warning("emoji catalog gateway push failed: " + ex.getMessage());
                    }
                }
            };
        }
        boolean chatOk = false;
        boolean emojiOk = false;
        try {
            port.addChatRelayListener(mapChatRelayListener);
            chatOk = true;
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("chat relay listener registration failed: " + ex.getMessage());
        }
        try {
            port.addEmojiCatalogListener(mapEmojiCatalogListener);
            emojiOk = true;
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("emoji catalog listener registration failed: " + ex.getMessage());
        }
        if (!chatOk || !emojiOk) {
            // Roll back any partial registration: the port is only "attached" once BOTH
            // listeners are live, so suppliers keep serving the fallback until then.
            if (chatOk) {
                try {
                    port.removeChatRelayListener(mapChatRelayListener);
                } catch (RuntimeException | LinkageError ignored) {
                    // best effort rollback
                }
            }
            if (emojiOk) {
                try {
                    port.removeEmojiCatalogListener(mapEmojiCatalogListener);
                } catch (RuntimeException | LinkageError ignored) {
                    // best effort rollback
                }
            }
            return;
        }
        attachedMapChatBridgePort = port;
        InternalGatewayServer gateway = gatewayServer;
        if (gateway != null && gateway.isEstablished()) {
            pushEmojiCatalogNow(gateway, port);
        }
    }

    private void detachMapChatBridgePort() {
        MapChatBridgePort old = attachedMapChatBridgePort;
        attachedMapChatBridgePort = null;
        if (old == null) {
            return;
        }
        try {
            if (mapChatRelayListener != null) {
                old.removeChatRelayListener(mapChatRelayListener);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // best effort (bridge may already be unregistered by its owner)
        }
        try {
            if (mapEmojiCatalogListener != null) {
                old.removeEmojiCatalogListener(mapEmojiCatalogListener);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // best effort
        }
    }

    /**
     * Schedules a 1-tick debounced FULL_SYNC push on the main thread when the gateway
     * stream is established.
     */
    void scheduleGatewayFullSync() {
        if (!isEnabled()) {
            return;
        }
        scheduleDebouncedFullSync(fullSyncPending,
                task -> getServer().getScheduler().runTaskLater(this, task, 1L),
                () -> gatewayServer,
                ex -> getLogger().warning("failed to schedule gateway FULL_SYNC: " + ex.getMessage()));
    }

    static boolean scheduleDebouncedFullSync(AtomicBoolean pending, Consumer<Runnable> scheduler,
            Supplier<InternalGatewayServer> gatewaySupplier, Consumer<RuntimeException> onError) {
        if (!pending.compareAndSet(false, true)) {
            return false;
        }
        try {
            scheduler.accept(() -> {
                pending.set(false);
                InternalGatewayServer gateway = gatewaySupplier.get();
                if (gateway != null && gateway.isEstablished()) {
                    gateway.pushFullSync();
                }
            });
            return true;
        } catch (RuntimeException ex) {
            pending.set(false);
            if (onError != null) {
                onError.accept(ex);
            }
            return false;
        }
    }

    // ------------------------------------------------------------------ player profile cache

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        // Capture every live-Bukkit value on the main thread before going asynchronous.
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        String skinUrl = "";
        String skinModel = "classic";
        var textures = player.getPlayerProfile().getTextures();
        if (textures != null) {
            if (textures.getSkin() != null) {
                skinUrl = textures.getSkin().toString();
            }
            if (textures.getSkinModel() != null) {
                skinModel = textures.getSkinModel().name().toLowerCase(Locale.ROOT);
            }
        }
        FuguIdentityLookupService identity = loadService(FuguIdentityLookupService.class);
        FuguPartyManager parties = partyManager;
        if (parties != null) {
            parties.setOnline(uuid, true);
        }
        final String capturedSkinUrl = skinUrl;
        final String capturedSkinModel = skinModel;
        getServer().getScheduler().runTaskLater(this, () -> {
            MapCompanionBridge bridge = companionBridge;
            if (bridge != null) {
                bridge.sendAllStates(uuid, System.currentTimeMillis(), true);
            }
        }, 20L);
        getServer().getScheduler().runTaskAsynchronously(this,
                () -> updatePlayerProfile(uuid, name, capturedSkinUrl, capturedSkinModel, identity));
        scheduleGatewayFullSync();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        FuguPartyManager parties = partyManager;
        if (parties != null) {
            parties.setOnline(uuid, false);
        }
        UnifiedWhisperService whisper = whisperService;
        // Web-viewer registration is owned by gateway RPC / gateway disconnect clear();
        // an MC quit must not unregister a still-viewing web session. Whisper /r state is
        // forgotten only when the player is not viewing the web map either.
        if (whisper != null && !webViewers.isViewing(uuid)) {
            whisper.forgetPlayer(uuid);
        }
        MapCompanionBridge bridge = companionBridge;
        if (bridge != null) {
            bridge.forgetPlayer(uuid);
        }
        lastGatewayActorState.remove(uuid);
        scheduleGatewayFullSync();
    }

    @EventHandler
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        scheduleGatewayFullSync();
    }

    private void updatePlayerProfile(UUID uuid, String name, String skinUrl, String skinModel,
            FuguIdentityLookupService identity) {
        MapDatabase db = database;
        if (db == null) {
            return;
        }
        try {
            String discordName = identity == null ? ""
                    : identity.resolveDiscordByMinecraftUuid(uuid).orElse("");
            db.upsertPlayerProfile(new MapDatabase.PlayerProfileRow(uuid,
                    name, discordName, skinUrl, skinModel, System.currentTimeMillis()));
        } catch (RuntimeException ex) {
            getLogger().warning("player profile cache update failed for " + name + ": " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ 10 Hz gateway actor delta

    private void publishGatewayActorDelta(long nowMs) {
        InternalGatewayServer gateway = gatewayServer;
        PlayerVisibilityTracker tracker = visibilityTracker;
        if (gateway == null || tracker == null || !gateway.isEstablished()) {
            return;
        }
        // Authoritative snapshot (main thread): the gateway projects per web viewer from
        // the encoded metadata; restricted-world actors carry zeroed coordinates.
        List<PlayerVisibilityTracker.AuthoritativeActorState> actors = tracker.snapshotAuthoritativeActors();
        if (actors == null) {
            actors = List.of();
        }
        List<MapActorDeltaCodec.ActorDelta> changed = new ArrayList<>();
        long worldHash = 0L;
        for (PlayerVisibilityTracker.AuthoritativeActorState state : actors) {
            if (state == null || state.playerUuid() == null) {
                continue;
            }
            worldHash ^= state.rawWorldName() == null ? 0L : state.rawWorldName().hashCode();
            int flags = visibilityFlagBits(state);
            double x = state.mappedWorld() && Double.isFinite(state.x()) ? state.x() : 0d;
            double y = state.mappedWorld() && Double.isFinite(state.y()) ? state.y() : 0d;
            double z = state.mappedWorld() && Double.isFinite(state.z()) ? state.z() : 0d;
            float yaw = state.mappedWorld() && Float.isFinite(state.yaw()) ? state.yaw() : 0f;
            float pitch = state.mappedWorld() && Float.isFinite(state.pitch()) ? state.pitch() : 0f;
            String signature = state.rawWorldName() + "|" + state.mappedWorld() + "|" + flags
                    + "|" + x + "|" + y + "|" + z + "|" + yaw + "|" + pitch;
            if (!signature.equals(lastGatewayActorState.get(state.playerUuid()))) {
                lastGatewayActorState.put(state.playerUuid(), signature);
                changed.add(MapActorDeltaCodec.ActorDelta.of(state.playerUuid(),
                        (float) x, (float) y, (float) z, yaw, pitch, yaw, flags, 0, 0f, 0));
            }
        }
        boolean heartbeatDue = nowMs - lastGatewayActorSendMs >= 1_000L;
        if (changed.isEmpty() && !heartbeatDue) {
            return;
        }
        byte[] frame = MapActorDeltaCodec.encode(
                new MapActorDeltaCodec.Frame(nowMs, worldHash, changed));
        if (gateway.pushDeltaState(frame)) {
            lastGatewayActorSendMs = nowMs;
        }
    }

    /**
     * Converts tracker-internal state bits to companion wire flags. The tracker uses
     * {@code FLAG_INVISIBLE=1, FLAG_SPECTATOR=2, FLAG_SAME_PARTY=4} while the companion
     * codec uses {@code ACTOR_FLAG_APPROXIMATE=1, ACTOR_FLAG_IN_PARTY=2, ACTOR_FLAG_SELF=4}:
     * raw tracker bits must never leak into {@code ActorEntry.flags} (only SELF / IN_PARTY /
     * APPROXIMATE are produced here).
     */
    public static int toCompanionActorFlags(UUID viewerUuid, PlayerVisibilityTracker.ProjectedPlayerState s) {
        if (s == null) {
            return 0;
        }
        int flags = 0;
        if (viewerUuid != null && viewerUuid.equals(s.playerUuid())) {
            flags |= MapStateCodec.ACTOR_FLAG_SELF;
        }
        if ((s.stateFlags() & PlayerVisibilityTracker.FLAG_SAME_PARTY) != 0) {
            flags |= MapStateCodec.ACTOR_FLAG_IN_PARTY;
        }
        if (s.view() != null
                && s.view().displayLevel() == MapVisibilityEngine.DisplayLevel.APPROXIMATE_CIRCLE) {
            flags |= MapStateCodec.ACTOR_FLAG_APPROXIMATE;
        }
        return flags;
    }

    /**
     * POV/navigation revocation dispatch gating: the gateway push fires for every affected
     * viewer; nav resync and the chat notice fire only when navigation was actually
     * cancelled for that viewer.
     */
    public static void dispatchPovOrNavRevoked(Runnable pushPovRevoked, Runnable navResync,
            Runnable chatNotify, boolean navCancelled) {
        if (pushPovRevoked != null) {
            pushPovRevoked.run();
        }
        if (navCancelled) {
            if (navResync != null) {
                navResync.run();
            }
            if (chatNotify != null) {
                chatNotify.run();
            }
        }
    }

    /**
     * FMA2 flag layout (v2): bit 15 {@link #AUTH_META_V2}, bits 8..9 visibility,
     * bit 10 invisible, bit 11 spectator, bit 12 mappedWorld, bits 0..7 pose flags (0 when unmapped).
     */
    static int visibilityFlagBits(PlayerVisibilityTracker.AuthoritativeActorState state) {
        int visBits = switch (state.visibility()) {
            case PUBLIC -> 0;
            case APPROXIMATE -> 1;
            case PARTY -> 2;
            case HIDDEN -> 3;
        };
        int bits = AUTH_META_V2 | ((visBits & 0x3) << 8);
        if (state.invisible()) {
            bits |= 1 << 10;
        }
        if (state.spectator()) {
            bits |= 1 << 11;
        }
        if (state.mappedWorld()) {
            bits |= 1 << 12;
            bits |= state.poseFlags() & 0xFF;
        }
        return bits;
    }

    /** Navigation permission probe (existence-hiding): projection must allow navigation. */
    boolean canNavigateToPlayer(UUID viewerUuid, MapCommand.PlayerRef target) {
        PlayerVisibilityTracker tracker = visibilityTracker;
        if (tracker == null || viewerUuid == null || target == null || target.uuid() == null) {
            return false;
        }
        Player targetPlayer = Bukkit.getPlayer(target.uuid());
        if (targetPlayer == null || targetPlayer.getWorld() == null) {
            return false;
        }
        MapVisibilityEngine.ProjectedActorView view = tracker.project(viewerUuid, target.uuid(),
                targetPlayer.getWorld().getName(), PlayerVisibilityTracker.isInvisiblePlayer(targetPlayer),
                targetPlayer.getGameMode() == org.bukkit.GameMode.SPECTATOR);
        return view != null && view.allowNavigation();
    }

    boolean canNavigateTo(UUID viewerUuid, UUID targetUuid) {
        PlayerVisibilityTracker tracker = visibilityTracker;
        if (tracker == null || viewerUuid == null || targetUuid == null) {
            return false;
        }
        Player targetPlayer = Bukkit.getPlayer(targetUuid);
        if (targetPlayer == null || targetPlayer.getWorld() == null) {
            return false;
        }
        MapVisibilityEngine.ProjectedActorView view = tracker.project(viewerUuid, targetUuid,
                targetPlayer.getWorld().getName(), PlayerVisibilityTracker.isInvisiblePlayer(targetPlayer),
                targetPlayer.getGameMode() == org.bukkit.GameMode.SPECTATOR);
        return view != null && view.allowNavigation();
    }

    private List<MapCommand.PlayerRef> onlinePlayerRefs() {
        List<MapCommand.PlayerRef> out = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            Location loc = player.getLocation();
            String world = loc.getWorld() == null ? "" : loc.getWorld().getName();
            out.add(new MapCommand.PlayerRef(player.getUniqueId(), player.getName(),
                    world, loc.getX(), loc.getY(), loc.getZ()));
        }
        return out;
    }

    private void forwardActorMotion(MapActorMotionListener.ActorMotionEvent event) {
        InternalGatewayServer gateway = gatewayServer;
        if (gateway != null) {
            gateway.pushActorMotion(event);
        }
    }

    // ------------------------------------------------------------------ command / status helpers

    public String statusText() {
        InternalGatewayServer gateway = gatewayServer;
        boolean runningGateway = gateway != null && gateway.isRunning();
        boolean established = gateway != null && gateway.isEstablished();
        int dirty = meshScheduler == null ? -1 : meshScheduler.pendingDirtyCount();
        return "FuguMap: gateway=" + (runningGateway ? gateway.actualPort() : "off")
                + " established=" + established
                + " online=" + Bukkit.getOnlinePlayers().size()
                + " webViewers=" + webViewers.size()
                + " pendingDirtyChunks=" + dirty;
    }

    private MapCommand mapCommand() {
        return new MapCommand(pinCommandActions(), navCommandActions(), this::findPlayerRef,
                eventCommandActions(), this::statusText, this::onlinePlayerRefs, this::reloadMap);
    }

    private MapCommand.PinActions pinCommandActions() {
        return new MapCommand.PinActions() {
            @Override
            public MapCommand.OpResult createQuickPersonalPin(UUID owner, String world,
                    double x, double y, double z, long nowMs) {
                MapPinService pins = pinService;
                if (pins == null) {
                    return MapCommand.OpResult.fail("ピン機能は現在利用できません。");
                }
                MapPinService.PinOpResult r = pins.createQuickPersonalPin(owner, world, x, y, z, nowMs);
                return new MapCommand.OpResult(r.ok(), r.message(), r.pinId());
            }

            @Override
            public MapCommand.OpResult createPersonalPin(UUID owner, String world, double x, double y, double z,
                    String name, String icon, String dyeColorId, long nowMs) {
                MapPinService pins = pinService;
                if (pins == null) {
                    return MapCommand.OpResult.fail("ピン機能は現在利用できません。");
                }
                MapPinService.PinOpResult r = pins.createPersonalPin(owner, world, x, y, z, name, icon, dyeColorId, nowMs);
                return new MapCommand.OpResult(r.ok(), r.message(), r.pinId());
            }

            @Override
            public boolean deletePersonalPin(UUID owner, UUID pinId) {
                MapPinService pins = pinService;
                return pins != null && pins.deletePersonalPin(owner, pinId).ok();
            }

            @Override
            public List<MapCommand.PinView> listPersonalPins(UUID owner) {
                MapPinService pins = pinService;
                if (pins == null) {
                    return List.of();
                }
                List<MapCommand.PinView> out = new ArrayList<>();
                for (MapDatabase.PersonalPinRow row : pins.listPersonalPins(owner)) {
                    out.add(new MapCommand.PinView(row.pinId(), row.name(), row.world(), row.x(), row.y(), row.z()));
                }
                return out;
            }
        };
    }

    private MapCommand.NavActions navCommandActions() {
        return new MapCommand.NavActions() {
            @Override
            public Optional<MapCommand.DeathView> mostUrgentDeath(UUID playerUuid) {
                DeathTrackingService deaths = deathService;
                if (deaths == null) {
                    return Optional.empty();
                }
                return deaths.findMostUrgentActiveDeath(playerUuid).map(row ->
                        new MapCommand.DeathView(row.deathId(), row.world(), row.x(), row.y(), row.z(), row.state()));
            }

            @Override
            public boolean startDeathNavigation(UUID viewer, MapCommand.DeathView death) {
                return startNav(viewer, new PlayerVisibilityTracker.NavigationTarget("death",
                        death.deathId(), "死亡地点", death.world(), death.x(), death.y(), death.z(),
                        sameDimension(viewer, death.world()), distanceTo(viewer, death.world(), death.x(), death.y(), death.z())));
            }

            @Override
            public boolean canNavigateToPlayer(UUID viewer, MapCommand.PlayerRef target) {
                return FuguMapPlugin.this.canNavigateToPlayer(viewer, target);
            }

            @Override
            public boolean startPlayerNavigation(UUID viewer, MapCommand.PlayerRef target) {
                boolean same = target.world() != null && target.world().equals(currentWorldName(viewer));
                double dist = same ? distanceTo(viewer, target.world(), target.x(), target.y(), target.z()) : 0.0d;
                return startNav(viewer, new PlayerVisibilityTracker.NavigationTarget("player",
                        target.uuid(), target.name(), target.world(), target.x(), target.y(), target.z(), same, dist));
            }

            @Override
            public boolean startPinNavigation(UUID viewer, MapCommand.PinView pin) {
                return startNav(viewer, new PlayerVisibilityTracker.NavigationTarget("pin",
                        pin.pinId(), pin.name(), pin.world(), pin.x(), pin.y(), pin.z(),
                        sameDimension(viewer, pin.world()), distanceTo(viewer, pin.world(), pin.x(), pin.y(), pin.z())));
            }

            @Override
            public void stopNavigation(UUID viewer) {
                PlayerVisibilityTracker tracker = visibilityTracker;
                if (tracker != null) {
                    tracker.stopNavigation(viewer);
                }
            }
        };
    }

    private boolean startNav(UUID viewer, PlayerVisibilityTracker.NavigationTarget target) {
        PlayerVisibilityTracker tracker = visibilityTracker;
        if (tracker == null) {
            return false;
        }
        MapVisibilityEngine.ProjectedActorView view = null;
        // Navigation to a player requires FULL_DETAIL projection for that target.
        if ("player".equals(target.targetKind()) && target.targetId() != null) {
            Player targetPlayer = Bukkit.getPlayer(target.targetId());
            if (targetPlayer == null) {
                return false;
            }
            view = tracker.project(viewer, target.targetId(), targetPlayer.getWorld().getName(),
                    PlayerVisibilityTracker.isInvisiblePlayer(targetPlayer), targetPlayer.getGameMode() == org.bukkit.GameMode.SPECTATOR);
            if (view == null || !view.allowNavigation()) {
                return false;
            }
        }
        tracker.startNavigation(viewer, target);
        return true;
    }

    private MapCommand.EventActions eventCommandActions() {
        return new MapCommand.EventActions() {
            @Override
            public MapCommand.EventView createAdminEvent(String title, String world, double x, double y, double z,
                    double radius, long startsAtMs, long expiresAtMs, String createdBy) {
                MapEventAggregator aggregator = eventAggregator;
                if (aggregator == null) {
                    return null;
                }
                MapDatabase.AdminEventRow row;
                try {
                    row = aggregator.createAdminEvent(title, "", MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                            world, x, y, z, radius, startsAtMs, expiresAtMs, createdBy);
                } catch (IllegalArgumentException ex) {
                    getLogger().warning("admin event create rejected: " + ex.getMessage());
                    return null;
                }
                if (row != null) {
                    scheduleGatewayFullSync();
                }
                return row == null ? null : new MapCommand.EventView(row.eventId(), row.title(), row.world(),
                        row.x(), row.y(), row.z(), row.radius());
            }

            @Override
            public boolean removeAdminEvent(String eventId) {
                MapEventAggregator aggregator = eventAggregator;
                boolean removed = aggregator != null && aggregator.removeAdminEvent(eventId);
                if (removed) {
                    scheduleGatewayFullSync();
                }
                return removed;
            }

            @Override
            public List<MapCommand.EventView> listEvents(long nowMs) {
                MapEventAggregator aggregator = eventAggregator;
                if (aggregator == null) {
                    return List.of();
                }
                List<MapCommand.EventView> out = new ArrayList<>();
                // Admin events live in the aggregator snapshot; load through the database for ids.
                MapDatabase db = database;
                if (db != null) {
                    for (MapDatabase.AdminEventRow row : db.loadActiveAdminEvents(nowMs)) {
                        out.add(new MapCommand.EventView(row.eventId(), row.title(), row.world(),
                                row.x(), row.y(), row.z(), row.radius()));
                    }
                }
                return out;
            }
        };
    }

    private Optional<MapCommand.PlayerRef> findPlayerRef(String name) {
        if (name == null) {
            return Optional.empty();
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getName().equalsIgnoreCase(name)) {
                Location loc = player.getLocation();
                String world = loc.getWorld() == null ? "" : loc.getWorld().getName();
                return Optional.of(new MapCommand.PlayerRef(player.getUniqueId(), player.getName(),
                        world, loc.getX(), loc.getY(), loc.getZ()));
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ bridge ports

    private MapCompanionBridge.VisibilityPort visibilityPort() {
        return new MapCompanionBridge.VisibilityPort() {
            @Override
            public List<MapCompanionBridge.ProjectedActor> snapshotVisiblePlayersFor(UUID viewerUuid) {
                PlayerVisibilityTracker tracker = visibilityTracker;
                if (tracker == null) {
                    return List.of();
                }
                List<MapCompanionBridge.ProjectedActor> out = new ArrayList<>();
                for (PlayerVisibilityTracker.ProjectedPlayerState s : tracker.snapshotVisiblePlayersFor(viewerUuid)) {
                    out.add(new MapCompanionBridge.ProjectedActor(s.playerUuid(), s.playerName(), s.worldName(),
                            s.x(), s.y(), s.z(), s.yaw(), s.pitch(), s.headYaw(),
                            toCompanionActorFlags(viewerUuid, s), s.view()));
                }
                return out;
            }

            @Override
            public boolean canNavigateTo(UUID viewerUuid, UUID targetUuid) {
                return FuguMapPlugin.this.canNavigateTo(viewerUuid, targetUuid);
            }

            @Override
            public void startNavigation(UUID viewerUuid, MapCompanionBridge.BridgeNav target) {
                PlayerVisibilityTracker tracker = visibilityTracker;
                if (tracker == null) {
                    return;
                }
                // Defense in depth: player navigation always requires allowNavigation().
                if ("player".equals(target.kind()) && target.targetId() != null
                        && !FuguMapPlugin.this.canNavigateTo(viewerUuid, target.targetId())) {
                    return;
                }
                boolean same = target.sameDimension() || sameDimension(viewerUuid, target.world());
                double dist = same
                        ? distanceTo(viewerUuid, target.world(), target.x(), target.y(), target.z()) : 0.0d;
                tracker.startNavigation(viewerUuid, new PlayerVisibilityTracker.NavigationTarget(
                        target.kind(), target.targetId(), target.label(), target.world(),
                        target.x(), target.y(), target.z(), same, dist));
            }

            @Override
            public void stopNavigation(UUID viewerUuid) {
                PlayerVisibilityTracker tracker = visibilityTracker;
                if (tracker != null) {
                    tracker.stopNavigation(viewerUuid);
                }
            }

            @Override
            public Optional<MapCompanionBridge.BridgeNav> currentNavigation(UUID viewerUuid) {
                PlayerVisibilityTracker tracker = visibilityTracker;
                if (tracker == null) {
                    return Optional.empty();
                }
                return tracker.currentNavigation(viewerUuid).map(n -> new MapCompanionBridge.BridgeNav(
                        n.targetKind(), n.targetId(), n.label(), n.worldName(), n.x(), n.y(), n.z(),
                        n.sameDimension(), n.distanceBlocks()));
            }

            @Override
            public void setVisibility(UUID playerUuid, int ordinal) {
                CoordinateShareService coord = coordService();
                if (coord == null) {
                    return;
                }
                String name = MapCompanionBridge.visibilityNameForOrdinal(ordinal);
                coord.setVisibility(String.valueOf(playerUuid), CoordinateShareService.Visibility.valueOf(name));
            }

            @Override
            public String currentWorldName(UUID playerUuid) {
                return FuguMapPlugin.this.currentWorldName(playerUuid);
            }
        };
    }

    private MapCompanionBridge.PinPort pinPort() {
        return new MapCompanionBridge.PinPort() {
            @Override
            public MapCompanionBridge.OpResult createPersonalPin(UUID owner, String world, double x, double y, double z,
                    String name, String icon, String dyeColorId, long nowMs) {
                MapPinService pins = pinService;
                if (pins == null) {
                    return MapCompanionBridge.OpResult.fail("pins_unavailable");
                }
                MapPinService.PinOpResult r = pins.createPersonalPin(owner, world, x, y, z, name, icon, dyeColorId, nowMs);
                return new MapCompanionBridge.OpResult(r.ok(), r.message(), r.pinId());
            }

            @Override
            public MapCompanionBridge.OpResult updatePersonalPin(UUID owner, UUID pinId, String name, String icon,
                    String dyeColorId, long nowMs) {
                MapPinService pins = pinService;
                if (pins == null || pinId == null) {
                    return MapCompanionBridge.OpResult.fail("pins_unavailable");
                }
                MapPinService.PinOpResult r = pins.updatePersonalPin(owner, pinId, name, icon, dyeColorId, nowMs);
                return new MapCompanionBridge.OpResult(r.ok(), r.message(), r.pinId());
            }

            @Override
            public MapCompanionBridge.OpResult deletePersonalPin(UUID owner, UUID pinId) {
                MapPinService pins = pinService;
                if (pins == null || pinId == null) {
                    return MapCompanionBridge.OpResult.fail("pins_unavailable");
                }
                MapPinService.PinOpResult r = pins.deletePersonalPin(owner, pinId);
                return new MapCompanionBridge.OpResult(r.ok(), r.message(), r.pinId());
            }

            @Override
            public List<MapCompanionBridge.BridgePin> listPersonalPins(UUID owner) {
                MapPinService pins = pinService;
                if (pins == null) {
                    return List.of();
                }
                List<MapCompanionBridge.BridgePin> out = new ArrayList<>();
                for (MapDatabase.PersonalPinRow row : pins.listPersonalPins(owner)) {
                    out.add(new MapCompanionBridge.BridgePin(row.pinId(), row.world(), row.x(), row.y(), row.z(),
                            row.name(), row.dyeColorId(), row.createdAtMs()));
                }
                return out;
            }

            @Override
            public MapCompanionBridge.OpResult placePartyPin(UUID actor, String world, double x, double y, double z,
                    String label, String dyeColorId, long nowMs) {
                MapPinService pins = pinService;
                if (pins == null) {
                    return MapCompanionBridge.OpResult.fail("pins_unavailable");
                }
                MapPinService.PinOpResult r = pins.placePartyPin(actor, world, x, y, z, label, dyeColorId, nowMs);
                return new MapCompanionBridge.OpResult(r.ok(), r.message(), r.pinId());
            }

            @Override
            public MapCompanionBridge.OpResult removePartyPin(UUID actor, UUID pinId) {
                MapPinService pins = pinService;
                if (pins == null || pinId == null) {
                    return MapCompanionBridge.OpResult.fail("pins_unavailable");
                }
                MapPinService.PinOpResult r = pins.removePartyPin(actor, pinId);
                return new MapCompanionBridge.OpResult(r.ok(), r.message(), r.pinId());
            }

            @Override
            public List<MapCompanionBridge.BridgePin> listPartyPins(UUID partyId) {
                MapPinService pins = pinService;
                if (pins == null || partyId == null) {
                    return List.of();
                }
                List<MapCompanionBridge.BridgePin> out = new ArrayList<>();
                for (MapDatabase.PartyPinRow row : pins.listPartyPins(partyId)) {
                    out.add(new MapCompanionBridge.BridgePin(row.pinId(), row.world(), row.x(), row.y(), row.z(),
                            row.label(), row.dyeColorId(), row.createdAtMs()));
                }
                return out;
            }
        };
    }

    private MapCompanionBridge.PartyPort partyPort() {
        return new MapCompanionBridge.PartyPort() {
            @Override
            public Optional<MapCompanionBridge.PartyView> findPartyByMember(UUID playerUuid) {
                FuguPartyManager parties = partyManager;
                if (parties == null || playerUuid == null) {
                    return Optional.empty();
                }
                return parties.findPartyByMember(playerUuid).map(snapshot -> {
                    List<UUID> members = new ArrayList<>();
                    for (PartyService.PartyMember member : snapshot.members()) {
                        members.add(member.playerUuid());
                    }
                    return new MapCompanionBridge.PartyView(snapshot.partyId(), snapshot.leaderUuid(),
                            members, snapshot.createdAtMs());
                });
            }

            @Override
            public PartyService.PartyActionResult invite(UUID inviter, UUID target, long nowMs) {
                return requireParties().invite(inviter, target, nowMs);
            }

            @Override
            public PartyService.PartyActionResult accept(UUID target, Optional<UUID> inviterFilter, long nowMs) {
                Player player = Bukkit.getPlayer(target);
                String name = player == null ? String.valueOf(target) : player.getName();
                return requireParties().acceptInvite(target, name, inviterFilter, nowMs);
            }

            @Override
            public PartyService.PartyActionResult leave(UUID member) {
                return requireParties().leave(member);
            }

            @Override
            public PartyService.PartyActionResult kick(UUID leader, UUID target) {
                return requireParties().kick(leader, target);
            }

            @Override
            public PartyService.PartyActionResult transferLeader(UUID leader, UUID newLeader) {
                return requireParties().transferLeader(leader, newLeader);
            }

            @Override
            public PartyService.PartyActionResult disband(UUID leader) {
                return requireParties().disband(leader);
            }

            private PartyService requireParties() {
                FuguPartyManager parties = partyManager;
                if (parties == null) {
                    throw new IllegalStateException("party_unavailable");
                }
                return parties;
            }
        };
    }

    private MapCompanionBridge.DeathPort deathPort() {
        return new MapCompanionBridge.DeathPort() {
            @Override
            public boolean markManuallyRecovered(UUID playerUuid, UUID deathId) {
                DeathTrackingService deaths = deathService;
                return deaths != null && deaths.markManuallyRecovered(playerUuid, deathId);
            }

            @Override
            public List<MapCompanionBridge.BridgeDeath> listDeaths(UUID playerUuid) {
                DeathTrackingService deaths = deathService;
                if (deaths == null) {
                    return List.of();
                }
                List<MapCompanionBridge.BridgeDeath> out = new ArrayList<>();
                for (MapDatabase.DeathRecordRow row : deaths.listDeaths(playerUuid)) {
                    out.add(new MapCompanionBridge.BridgeDeath(row.deathId(), row.world(), row.x(), row.y(), row.z(),
                            row.state(), row.diedAtMs(), row.remainingStacks(), row.recoveredStacks(), row.lostStacks()));
                }
                return out;
            }
        };
    }

    private MapCompanionBridge.MeshPort meshPort() {
        return (world, chunkX, chunkZ) -> {
            ChunkMeshScheduler mesher = meshScheduler;
            return mesher == null ? Optional.empty() : mesher.cachedTilePayload(world, chunkX, chunkZ);
        };
    }

    private MapCompanionBridge.EventPort eventPort() {
        return nowMs -> {
            MapEventAggregator aggregator = eventAggregator;
            if (aggregator == null) {
                return List.of();
            }
            List<MapCompanionBridge.BridgeEvent> out = new ArrayList<>();
            for (MapEventProvider.MapEventMarker marker : aggregator.snapshotAll(nowMs)) {
                out.add(new MapCompanionBridge.BridgeEvent(marker.eventId(), marker.category().name(),
                        marker.title(), marker.worldName(), marker.x(), marker.y(), marker.z(),
                        marker.radius(), marker.startsAtMs(), marker.expiresAtMs(), marker.locationVisible()));
            }
            return out;
        };
    }

    // ------------------------------------------------------------------ small helpers

    private List<String> onlinePlayerNames() {
        List<String> out = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            out.add(player.getName());
        }
        return out;
    }

    private List<UUID> onlinePlayerUuids() {
        List<UUID> out = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            out.add(player.getUniqueId());
        }
        return out;
    }

    private String currentWorldName(UUID playerUuid) {
        Player player = playerUuid == null ? null : Bukkit.getPlayer(playerUuid);
        if (player == null || player.getWorld() == null) {
            return "";
        }
        return player.getWorld().getName();
    }

    private boolean sameDimension(UUID viewer, String world) {
        String current = currentWorldName(viewer);
        return !current.isEmpty() && current.equals(world);
    }

    private double distanceTo(UUID viewer, String world, double x, double y, double z) {
        Player player = viewer == null ? null : Bukkit.getPlayer(viewer);
        if (player == null) {
            return 0.0d;
        }
        Location loc = player.getLocation();
        World playerWorld = loc.getWorld();
        if (playerWorld == null || !playerWorld.getName().equals(world)) {
            return 0.0d;
        }
        double dx = loc.getX() - x;
        double dy = loc.getY() - y;
        double dz = loc.getZ() - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static UUID parseUuidOrNull(String playerId) {
        if (playerId == null) {
            return null;
        }
        try {
            return UUID.fromString(playerId.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static void writeUuid(DataOutputStream dos, UUID uuid) throws IOException {
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
    }

    private static void writeUtf8(DataOutputStream dos, String value) throws IOException {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        dos.writeInt(bytes.length);
        dos.write(bytes);
    }
}
