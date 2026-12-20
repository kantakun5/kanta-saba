package dev.fugu.discord.hub;

import dev.fugu.api.map.FuguIdentityLookupService;
import dev.fugu.api.map.MapChatBridgeSpi;
import dev.fugu.api.onboarding.ChatSummaryProbe;
import dev.fugu.api.summary.LifeKind;
import dev.fugu.api.summary.PlayerLifeLog;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.discord.hub.catchup.CatchUpStub;
import dev.fugu.discord.hub.chat.BidirectionalChatBridge;
import dev.fugu.discord.hub.chat.ChatSoundService;
import dev.fugu.discord.hub.chat.DiscordEmojiWireCodec;
import dev.fugu.discord.hub.chat.DiscordSrvChatHook;
import dev.fugu.discord.hub.chat.DiscordHubMapChatBridge;
import dev.fugu.discord.hub.chat.DiscordSrvEmojiBridge;
import dev.fugu.discord.hub.chat.DiscordUsernameResolver;
import dev.fugu.discord.hub.chat.EmojiCatalog;
import dev.fugu.discord.hub.chat.EmojiCommand;
import dev.fugu.discord.hub.chat.EmojiText;
import dev.fugu.discord.hub.chat.JdaEmojiCatalogLoader;
import dev.fugu.discord.hub.chat.LinkedChatFormatter;
import dev.fugu.discord.hub.chat.MinecraftChatListener;
import dev.fugu.discord.hub.chat.PublicChat;
import dev.fugu.discord.hub.chat.PublicChatSink;
import dev.fugu.discord.hub.eventlog.DiscordSrvEventSuppressor;
import dev.fugu.discord.hub.eventlog.EventLogBukkitListener;
import dev.fugu.discord.hub.eventlog.EventLogConfig;
import dev.fugu.discord.hub.eventlog.EventLogMessage;
import dev.fugu.discord.hub.eventlog.EventLogSender;
import dev.fugu.discord.hub.eventlog.EventLogService;
import dev.fugu.discord.hub.identity.DiscordHubIdentityLookupService;
import dev.fugu.discord.hub.identity.IdentityAdoptJoinListener;
import dev.fugu.discord.hub.identity.IdentityRevocationMonitor;
import dev.fugu.discord.hub.identity.LinkIdentityAdopter;
import dev.fugu.discord.hub.link.AllowlistDiscordLinkSource;
import dev.fugu.discord.hub.link.DiscordAccountLinkedHook;
import dev.fugu.discord.hub.link.DiscordLinkGate;
import dev.fugu.discord.hub.link.DiscordLinkSource;
import dev.fugu.discord.hub.link.DiscordSrvLinkHistory;
import dev.fugu.discord.hub.link.DiscordSrvLinkSource;
import dev.fugu.discord.hub.link.LinkEnforcementPolicy;
import dev.fugu.discord.hub.link.LinkGraceKickListener;
import dev.fugu.discord.hub.link.RequiredLinkJoinListener;
import dev.fugu.discord.hub.link.WhitelistAutoAddService;
import dev.fugu.discord.hub.presence.DiscordSrvPresenceLookup;
import dev.fugu.discord.hub.presence.DiscordSrvVoiceLookup;
import dev.fugu.discord.hub.presence.FuguDiscordExpansion;
import dev.fugu.discord.hub.presence.PresenceBridge;
import dev.fugu.discord.hub.presence.PresencePrivacyStore;
import dev.fugu.discord.hub.presence.PresenceViewService;
import dev.fugu.discord.hub.presence.VoiceStateTracker;
import dev.fugu.discord.hub.summary.AbsenceTracker;
import dev.fugu.discord.hub.summary.AdvancementLifeListener;
import dev.fugu.discord.hub.summary.ChatLog;
import dev.fugu.discord.hub.summary.ChatSummaryService;
import dev.fugu.discord.hub.summary.KimiKey;
import dev.fugu.discord.hub.summary.KimiSummaryClient;
import dev.fugu.discord.hub.summary.LifeLog;
import dev.fugu.discord.hub.summary.SummaryCache;
import dev.fugu.discord.hub.summary.SummaryCoordinator;
import dev.fugu.discord.hub.summary.SummaryLimits;
import dev.fugu.discord.hub.summary.SummaryModel;
import dev.fugu.discord.hub.summary.SummaryRateLimit;
import dev.fugu.discord.hub.summary.SummarySent;
import dev.fugu.discord.hub.summary.SummaryVoiceFeed;
import dev.fugu.identity.IdentityRegistry;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import io.papermc.paper.ban.BanListType;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.bukkit.ban.ProfileBanList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * S4 Hub: required Discord link, identity adopt, presence cache, catch-up stub.
 *
 * <p>DiscordSRV owns bidirectional chat delivery.
 */
public final class FuguDiscordHubPlugin extends JavaPlugin {
    private static final String NOTICE_CHANNEL = "fugu:notice_s2c";
    private static final long GATEWAY_EMOJI_HEARTBEAT_MS = 180_000L;

    private record PlayerDiscordLink(UUID playerId, String discordId) {}

    private BidirectionalChatBridge chatBridge;
    private ChatSoundService chatSound;
    private DiscordUsernameResolver usernameResolver;
    private final AtomicReference<DiscordLinkSource> linkSource = new AtomicReference<>();
    private DiscordLinkGate linkGate;
    private IdentityRegistry identityRegistry;
    private LinkIdentityAdopter identityAdopter;
    private IdentityAdoptJoinListener identityAdoptListener;
    private volatile DiscordHubIdentityLookupService identityLookupService;
    private IdentityRevocationMonitor identityRevocationMonitor;
    private org.bukkit.scheduler.BukkitTask identityHookTask;
    private org.bukkit.scheduler.BukkitTask identityBanPollTask;
    private LinkGraceKickListener graceKickListener;
    private PresenceBridge presenceBridge;
    private DiscordSrvPresenceLookup presenceLookup;
    private PresencePrivacyStore presencePrivacy;
    private VoiceStateTracker voiceTracker;
    private DiscordSrvVoiceLookup voiceLookup;
    private PresenceViewService presenceViewService;
    private boolean voiceStateEnabled;
    private long presenceTtlMillis;
    private CatchUpStub catchUpStub;
    private boolean linkRequired;
    private int graceSeconds;
    private boolean linkEnforcementRegistered;
    private EmojiCatalog emojiCatalog;
    private EmojiSyncController emojiSync;
    private org.bukkit.scheduler.BukkitTask gatewayEmojiSyncTask;
    private volatile DiscordSrvEmojiBridge emojiBridge;
    private volatile DiscordHubMapChatBridge mapChatBridge;
    // Immutable config snapshots refreshed on the main thread (onEnable / after reloadConfig)
    // so asynchronous web-chat RPC threads never call getConfig() directly.
    private volatile Set<UUID> mapChatMutedUuids = Set.of();
    private volatile Set<String> mapChatMutedDiscordIds = Set.of();
    private volatile String identityGuildId = "";
    private boolean emojiHooked;
    private boolean emojiGaveUp;
    private ChatLog chatLog;
    private LifeLog lifeLog;
    private AbsenceTracker absenceTracker;
    private SummarySent summarySent;
    private SummaryLimits summaryLimits;
    private SummaryCoordinator summaryCoordinator;
    private KimiSummaryClient kimiClient;
    private java.nio.file.Path kimiKeyPath;
    private boolean summaryAvailabilityLogged;
    private SummaryVoiceFeed voiceFeed;
    private boolean voiceHooked;
    private boolean voiceWaitLogged;
    private Set<String> voiceChannelIds = Set.of();
    private EventLogService eventLogService;
    private DiscordSrvEventSuppressor eventLogSuppressor;
    private boolean eventLogHooked;
    private boolean eventLogGaveUp;
    private final AtomicBoolean eventLogPollInFlight = new AtomicBoolean(false);
    private WhitelistAutoAddService whitelistAutoAddService;
    private Object whitelistHookApi;
    private Object whitelistHook;
    private Object whitelistHookLinkManager;
    private boolean whitelistHookAttached;
    private boolean whitelistBaselineEstablished;
    private final AtomicLong whitelistGeneration = new AtomicLong(0L);

    @Override
    public void onEnable() {
        saveDefaultConfig();
        linkRequired = getConfig().getBoolean("link-required", true);
        graceSeconds = getConfig().getInt("link-grace-seconds", 120);
        String initialEmojiGuildId = readEmojiGuildId();
        warnIfMalformedEmojiGuildId(initialEmojiGuildId);
        chatBridge = new BidirectionalChatBridge(getConfig().getInt("chat-recent-limit", 64));
        chatSound =
                new ChatSoundService(
                        getConfig().getLong("chat-sound-debounce-ms", 500L),
                        getDataFolder().toPath().resolve("chatsound-prefs.tsv"),
                        getLogger());
        chatSound.load();
        usernameResolver = new DiscordUsernameResolver(getLogger());
        usernameResolver.setLookup(this::lookupDiscordUsername);
        presenceTtlMillis =
                Math.max(5_000L, getConfig().getLong("presence-ttl-seconds", 120L) * 1000L);
        presenceBridge = new PresenceBridge(presenceTtlMillis);
        presenceLookup = new DiscordSrvPresenceLookup(getLogger());
        presencePrivacy =
                new PresencePrivacyStore(
                        getDataFolder()
                                .toPath()
                                .resolve(
                                        getConfig()
                                                .getString(
                                                        "presence-privacy-file",
                                                        "presence-privacy.yml")),
                        getLogger());
        voiceStateEnabled = getConfig().getBoolean("voice-state-enabled", true);
        voiceTracker = new VoiceStateTracker(presenceTtlMillis);
        voiceLookup = new DiscordSrvVoiceLookup(getLogger());
        presenceViewService =
                new PresenceViewService(
                        presenceBridge,
                        voiceTracker,
                        presencePrivacy,
                        voiceStateEnabled,
                        presenceTtlMillis,
                        System::currentTimeMillis);
        getServer()
                .getServicesManager()
                .register(TabDataSource.class, presenceViewService, this, ServicePriority.Normal);
        getLogger()
                .info(
                        "TAB presence provider="
                                + PresenceViewService.PROVIDER_ID
                                + " voice="
                                + (voiceStateEnabled ? "on" : "off")
                                + " hidden="
                                + presencePrivacy.hiddenCount()
                                + (presencePrivacy.isCorrupt() ? " privacy=corrupt" : ""));
        catchUpStub =
                new CatchUpStub(
                        chatBridge,
                        getConfig().getBoolean("catchup-enabled", true),
                        getConfig().getInt("catchup-max-lines", 20));
        emojiCatalog = new EmojiCatalog();
        emojiSync = new EmojiSyncController(emojiCatalog, initialEmojiGuildId);

        try {
            java.nio.file.Path db =
                    getDataFolder().toPath().resolve("identity-registry.sqlite");
            java.nio.file.Files.createDirectories(getDataFolder().toPath());
            identityRegistry = new IdentityRegistry(db);
            identityAdopter = new LinkIdentityAdopter(identityRegistry, getLogger());
            getLogger().info("Identity registry open revision=" + identityRegistry.revision());
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Identity registry failed to open", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        eventLogService =
                new EventLogService(
                        getLogger(),
                        new LazyEventLogSender(),
                        EventLogConfig.fromSection(getConfig()));
        eventLogSuppressor = new DiscordSrvEventSuppressor(getLogger(), eventLogService);
        whitelistAutoAddService = createWhitelistAutoAddService();
        startChatSummary();

        getServer().getMessenger().registerOutgoingPluginChannel(this, DiscordEmojiWireCodec.CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, NOTICE_CHANNEL);

        AllowlistDiscordLinkSource fallback = buildAllowlist();
        linkSource.set(fallback);
        linkGate = new DiscordLinkGate(linkRequired, new DelegatingLinkSource(linkSource));
        String initialIdentityGuildId = readIdentityGuildId();
        warnIfMalformedIdentityGuildId(initialIdentityGuildId);
        identityLookupService =
                new DiscordHubIdentityLookupService(
                        identityRegistry,
                        linkSource::get,
                        discordId ->
                                presenceLookup.checkGuildMembership(discordId, initialIdentityGuildId),
                        this::lookupLinkedMcUuid,
                        discordId ->
                                presenceLookup.lookupDisplayName(discordId, initialIdentityGuildId),
                        this::isMinecraftUuidBanned,
                        this::lookupMinecraftPlayerName,
                        System::currentTimeMillis,
                        getLogger());
        identityRevocationMonitor =
                new IdentityRevocationMonitor(
                        identityLookupService,
                        initialIdentityGuildId,
                        () -> presenceLookup.lookupMainGuildId(),
                        identityLookupService::findMinecraftUuidForRevocation,
                        getLogger());
        identityLookupService.setNonBannedObserver(
                identityRevocationMonitor::seedNonBannedIfAbsent);
        getServer()
                .getServicesManager()
                .register(
                        FuguIdentityLookupService.class,
                        identityLookupService,
                        this,
                        ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(identityRevocationMonitor, this);
        identityAdoptListener =
                new IdentityAdoptJoinListener(
                        getLogger(),
                        new DelegatingLinkSource(linkSource),
                        identityAdopter,
                        getConfig().getBoolean("identity-kick-on-conflict", true),
                        identityRevocationMonitor::notifyConflictKick);
        getServer().getPluginManager().registerEvents(identityAdoptListener, this);

        refreshMapChatConfigSnapshots();
        mapChatBridge =
                new DiscordHubMapChatBridge(
                        emojiCatalog,
                        this::lookupMemberRoleIds,
                        this::isPlayerLinked,
                        uuid ->
                                identityLookupService == null
                                        ? isMinecraftUuidBanned(uuid)
                                        : identityLookupService.isMinecraftBanned(uuid),
                        uuid -> {
                            DiscordLinkSource src = linkSource.get();
                            return src == null ? Optional.empty() : src.discordId(uuid);
                        },
                        (discordId, guildId) ->
                                presenceLookup.checkMemberTimedOut(discordId, guildId),
                        () -> this.identityGuildId,
                        () -> this.mapChatMutedUuids,
                        () -> this.mapChatMutedDiscordIds,
                        getLogger());
        mapChatBridge.setMcBroadcaster(
                component -> runSync(() -> Bukkit.broadcast(component)));
        mapChatBridge.setChatSoundNotifier(
                senderUuid -> {
                    if (chatSound != null) {
                        chatSound.notifyOthers(senderUuid, this, this::sendCompanionChatSound);
                    }
                });
        mapChatBridge.setPublicChatSink(publicChat());
        DiscordHubMapChatBridge.DiscordMainChannelSender discordMainChannelSender;
        try {
            discordMainChannelSender =
                    new DiscordHubMapChatBridge.JdaDiscordMainChannelSender(
                            () -> emojiBridge, getLogger());
        } catch (LinkageError | RuntimeException ex) {
            discordMainChannelSender = (content, onSentMessageId) -> false;
        }
        mapChatBridge.setDiscordMainChannelSender(discordMainChannelSender);
        mapChatBridge.setSeenMessageSink(
                messageId -> {
                    DiscordSrvEmojiBridge bridge = emojiBridge;
                    if (bridge != null) {
                        bridge.markMessageSeen(messageId);
                    }
                });
        MinecraftChatListener minecraftChatListener =
                new MinecraftChatListener(
                        chatBridge,
                        usernameResolver,
                        chatSound,
                        publicChat(),
                        emojiCatalog,
                        this,
                        this::sendCompanionChatSound,
                        this::lookupMemberRoleIds,
                        this::isPlayerLinked);
        minecraftChatListener.setMapChatNotifier(
                event -> {
                    DiscordHubMapChatBridge bridge = mapChatBridge;
                    if (bridge != null) {
                        bridge.publishChatRelay(event);
                    }
                });
        getServer().getPluginManager().registerEvents(minecraftChatListener, this);

        getServer()
                .getPluginManager()
                .registerEvents(new EventLogBukkitListener(eventLogService, this::runAsync), this);

        try {
            new DiscordSrvChatHook(getLogger(), chatBridge).tryRegister(this);
        } catch (RuntimeException ex) {
            getLogger().log(Level.WARNING, "Discord chat hook failed (ignored)", ex);
        }

        chatBridge.addListener(
                event -> {
                    if (event.direction()
                            != BidirectionalChatBridge.Direction.DISCORD_TO_MINECRAFT) {
                        return;
                    }
                    runSync(
                            () -> {
                                String sender =
                                        LinkedChatFormatter.safeDiscordSender(
                                                event.sender());
                                Component component =
                                        formatInjectedDiscordComponent(
                                                sender, event.message(), emojiCatalog);
                                Bukkit.broadcast(component);
                                chatSound.notifyOthers(
                                        null, this, this::sendCompanionChatSound);
                                String shown = EmojiText.toMinecraft(event.message());
                                if (PublicChat.keep(shown)) {
                                    publicChat()
                                            .accept(
                                                    "dc",
                                                    sender,
                                                    shown,
                                                    System.currentTimeMillis());
                                }
                                DiscordHubMapChatBridge bridge = mapChatBridge;
                                if (bridge != null) {
                                    try {
                                        bridge.notifyDiscordChat(
                                                null,
                                                sender,
                                                event.message(),
                                                System.currentTimeMillis());
                                    } catch (RuntimeException ignored) {
                                        // Web relay must never break the inject path.
                                    }
                                }
                            });
                });

        emojiBridge =
                new DiscordSrvEmojiBridge(
                        getLogger(),
                        emojiCatalog,
                        chatBridge,
                        publicChat(),
                        voiceChannelIds,
                        () -> getConfig().getBoolean("emoji-enabled", true),
                        usernameResolver,
                        this::lookupLinkedMcUuid,
                        this::lookupMemberRoleIds,
                        this::isPlayerLinked,
                        linkedMcUuid ->
                                chatSound.notifyOthers(
                                        linkedMcUuid, this, this::sendCompanionChatSound),
                        () -> emojiSync != null && emojiSync.isEmojiGuildPinned(),
                        () -> getConfig().getString("player-chat-webhook-approved-guild-id", ""),
                        () -> getConfig().getString("player-chat-webhook-approved-channel-id", ""));
        emojiBridge.setMapChatNotifier(
                event -> {
                    DiscordHubMapChatBridge bridge = mapChatBridge;
                    if (bridge != null) {
                        bridge.publishChatRelay(event);
                    }
                });
        // Register only after every relay dependency (emoji bridge included) is wired.
        getServer()
                .getServicesManager()
                .register(MapChatBridgeSpi.class, mapChatBridge, this, ServicePriority.Normal);

        EmojiCommand emojiCommand =
                new EmojiCommand(emojiCatalog, this::lookupMemberRoleIds, this::isPlayerLinked);
        var emojiPluginCommand = getCommand("emoji");
        if (emojiPluginCommand != null) {
            emojiPluginCommand.setExecutor(emojiCommand);
            emojiPluginCommand.setTabCompleter(emojiCommand);
        }

        getServer()
                .getPluginManager()
                .registerEvents(
                        new Listener() {
                            @EventHandler
                            public void onRegisterChannel(PlayerRegisterChannelEvent event) {
                                if (DiscordEmojiWireCodec.CHANNEL.equals(event.getChannel())) {
                                    pushEmojiCatalogAsync(event.getPlayer());
                                }
                            }

                            @EventHandler
                            public void onJoin(PlayerJoinEvent event) {
                                Player player = event.getPlayer();
                                runLater(
                                        () -> {
                                            if (player.isOnline()
                                                    && player.getListeningPluginChannels()
                                                            .contains(
                                                                    DiscordEmojiWireCodec
                                                                            .CHANNEL)) {
                                                pushEmojiCatalogAsync(player);
                                            }
                                        },
                                        40L);
                            }

                            @EventHandler
                            public void onQuit(PlayerQuitEvent event) {
                                if (chatSound != null && event.getPlayer() != null) {
                                    chatSound.forget(event.getPlayer().getUniqueId());
                                }
                            }
                        },
                        this);

        Bukkit.getScheduler().runTaskTimer(this, this::tryHookVoice, 40L, 40L);
        Bukkit.getScheduler().runTaskTimer(this, this::tryHookEmoji, 40L, 40L);
        Bukkit.getScheduler().runTaskTimer(this, this::tryHookEventLog, 40L, 40L);
        Bukkit.getScheduler()
                .runTaskTimerAsynchronously(this, this::refreshEmojiCatalog, 100L, 20L * 300L);
        runLater(this::syncEmojiCatalogToMediaGatewayAsync, 40L);
        gatewayEmojiSyncTask =
                Bukkit.getScheduler()
                        .runTaskTimer(this, this::checkGatewayEmojiCatalogSync, 1200L, 1200L);
        if (!getConfig().getBoolean("emoji-enabled", true)) {
            getLogger().info("emoji render off (chat bridge remains active)");
        }

        Bukkit.getScheduler().runTaskTimer(this, this::tryAttachDiscordSrvLinkSource, 20L, 40L);
        identityHookTask =
                Bukkit.getScheduler().runTaskTimer(this, this::tryHookIdentityRevocation, 20L, 40L);
        identityBanPollTask =
                Bukkit.getScheduler().runTaskTimer(this, this::pollIdentityBanDiff, 600L, 600L);

        long pollTicks = Math.max(20L, getConfig().getLong("presence-poll-seconds", 30L) * 20L);
        Bukkit.getScheduler().runTaskTimer(this, this::pollPresence, pollTicks, pollTicks);

        registerPlaceholderExpansion();

        if (linkRequired) {
            DiscordLinkSource source = linkSource.get();
            boolean attached = source instanceof DiscordSrvLinkSource;
            int allowlistSize =
                    source instanceof AllowlistDiscordLinkSource allow ? allow.size() : 0;
            if (LinkEnforcementPolicy.shouldEnforce(true, attached, allowlistSize)) {
                registerLinkEnforcement();
            } else {
                getLogger()
                        .severe(
                                "link-required=true is FAIL-OPEN: DiscordSRV link source is not attached and allowlist-links is empty. "
                                        + "Enforcement starts only after DiscordSRV attaches.");
            }
        } else {
            getLogger().info("Link enforcement=off");
        }

        getLogger()
                .info(
                        "FuguDiscordHub enabled linkRequired="
                                + linkRequired
                                + " graceSeconds="
                                + graceSeconds
                                + " identityRevision="
                                + identityRegistry.revision()
                                + " catchup="
                                + getConfig().getBoolean("catchup-enabled", true)
                                + " emojiGuildPinned="
                                + (emojiSync != null && emojiSync.isEmojiGuildPinned())
                                + " eventLogEnabled="
                                + (eventLogService != null
                                        && eventLogService.config().configured()));
    }

    private void sendCompanionChatSound(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            byte[] payload = encodeCompanionChatSoundNotice();
            player.sendPluginMessage(this, NOTICE_CHANNEL, payload);
        } catch (NoClassDefFoundError | RuntimeException ex) {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.4f, 1.6f);
        }
    }

    static byte[] encodeCompanionChatSoundNotice() {
        return NoticeS2C.plain("chat_sound", "chat").encode();
    }

    static Component formatInjectedDiscordComponent(
            String author, String rawMessage, EmojiCatalog catalog) {
        String sender = LinkedChatFormatter.safeDiscordSender(author);
        List<EmojiText.Segment> segments =
                EmojiText.parseCustomEmojis(rawMessage == null ? "" : rawMessage, catalog);
        TextComponent.Builder body = Component.text();
        for (EmojiText.Segment segment : segments) {
            if (segment instanceof EmojiText.TextSegment textSeg) {
                String converted = EmojiText.toMinecraft(textSeg.text());
                body.append(Component.text(converted, NamedTextColor.WHITE));
            } else if (segment instanceof EmojiText.CustomEmojiSegment emojiSeg) {
                String colonAlias = ":" + emojiSeg.alias() + ":";
                body.append(
                        Component.text(colonAlias, NamedTextColor.WHITE)
                                .insertion(
                                        LinkedChatFormatter.EMOJI_INSERTION_PREFIX
                                                + emojiSeg.id()
                                                + ":"
                                                + emojiSeg.alias())
                                .hoverEvent(HoverEvent.showText(Component.text(colonAlias))));
            }
        }
        return Component.text()
                .append(Component.text(sender, NamedTextColor.WHITE))
                .append(Component.text(": ", NamedTextColor.WHITE))
                .append(body.build())
                .build();
    }

    static int injectEmojiIntoCatalog(
            EmojiCatalog catalog, String name, String id, boolean animated) {
        if (catalog == null
                || name == null
                || id == null
                || !EmojiCatalog.NAME.matcher(name).matches()
                || !EmojiCatalog.ID.matcher(id).matches()) {
            return -1;
        }
        List<EmojiCatalog.Entry> updated = new ArrayList<>();
        for (EmojiCatalog.Entry existing : catalog.all()) {
            if (!existing.id().equals(id)) {
                updated.add(existing);
            }
        }
        updated.add(new EmojiCatalog.Entry(name, id, animated));
        catalog.replace(updated);
        return catalog.all().size();
    }

    static Optional<String> resolveDiscordUsername(
            UUID minecraftUuid,
            DiscordLinkSource source,
            Function<String, String> configStringLookup,
            Function<String, Optional<String>> jdaUsernameLookup) {
        if (minecraftUuid == null || source == null) {
            return Optional.empty();
        }
        Optional<String> snowflake = source.discordId(minecraftUuid);
        if (snowflake.isEmpty()) {
            return Optional.empty();
        }
        // Prefer config override map mc-uuid=username or snowflake=username. Never expose the
        // numeric snowflake in Minecraft chat.
        if (configStringLookup != null) {
            String byUuid = configStringLookup.apply("discord-usernames." + minecraftUuid);
            if (byUuid != null && !byUuid.isBlank() && !LinkedChatFormatter.isSnowflake(byUuid)) {
                return Optional.of(byUuid.trim());
            }
            String bySnowflake = configStringLookup.apply("discord-usernames." + snowflake.get());
            if (bySnowflake != null
                    && !bySnowflake.isBlank()
                    && !LinkedChatFormatter.isSnowflake(bySnowflake)) {
                return Optional.of(bySnowflake.trim());
            }
        }
        if (jdaUsernameLookup != null) {
            return jdaUsernameLookup
                    .apply(snowflake.get())
                    .map(String::strip)
                    .filter(s -> !s.isBlank() && !LinkedChatFormatter.isSnowflake(s));
        }
        return Optional.empty();
    }

    private Optional<UUID> lookupLinkedMcUuid(String discordUserId) {
        if (presenceLookup == null || discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        return presenceLookup.lookupMinecraftUuid(discordUserId);
    }

    private String readIdentityGuildId() {
        String raw = getConfig().getString("identity-guild-id", "");
        return raw == null ? "" : raw.strip();
    }

    private void warnIfMalformedIdentityGuildId(String guildId) {
        validateIdentityGuildIdWarning(guildId).ifPresent(getLogger()::warning);
    }

    static Optional<String> validateIdentityGuildIdWarning(String guildId) {
        if (guildId != null
                && !guildId.isEmpty()
                && !JdaEmojiCatalogLoader.isValidGuildSnowflake(guildId)) {
            return Optional.of(
                    "identity-guild-id is malformed; identity guild checks will fail-closed (UNAVAILABLE)");
        }
        return Optional.empty();
    }

    private <T> T callOnMainThread(Callable<T> task, long timeoutMs, T fallbackOnFailure) {
        if (task == null) {
            return fallbackOnFailure;
        }
        if (Bukkit.isPrimaryThread()) {
            try {
                return task.call();
            } catch (Exception ex) {
                getLogger()
                        .log(
                                Level.WARNING,
                                "Primary-thread identity call failed: "
                                        + ex.getClass().getSimpleName(),
                                ex);
                return fallbackOnFailure;
            }
        }
        if (!isEnabled()) {
            return fallbackOnFailure;
        }
        try {
            return Bukkit.getScheduler()
                    .callSyncMethod(this, task)
                    .get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            getLogger().fine("Main-thread identity call interrupted");
            return fallbackOnFailure;
        } catch (ExecutionException | TimeoutException | RuntimeException ex) {
            getLogger()
                    .log(
                            Level.WARNING,
                            "Main-thread identity call failed: " + ex.getClass().getSimpleName(),
                            ex);
            return fallbackOnFailure;
        }
    }

    private boolean isMinecraftUuidBanned(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        return callOnMainThread(
                () -> {
                    ProfileBanList banList = Bukkit.getBanList(BanListType.PROFILE);
                    if (banList == null) {
                        return true;
                    }
                    return banList.isBanned(Bukkit.createProfile(uuid));
                },
                2000L,
                true);
    }

    private Optional<String> lookupMinecraftPlayerName(UUID uuid) {
        if (uuid == null) {
            return Optional.empty();
        }
        return callOnMainThread(
                () -> {
                    Player online = Bukkit.getPlayer(uuid);
                    if (online != null) {
                        String name = online.getName();
                        if (name != null && !name.isBlank()) {
                            return Optional.of(name.strip());
                        }
                    }
                    OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
                    String name = offline == null ? null : offline.getName();
                    return (name == null || name.isBlank())
                            ? Optional.empty()
                            : Optional.of(name.strip());
                },
                2000L,
                Optional.empty());
    }

    private void tryHookIdentityRevocation() {
        if (!isEnabled() || identityRevocationMonitor == null) {
            return;
        }
        if (Bukkit.getPluginManager().getPlugin("DiscordSRV") == null) {
            return;
        }
        identityRevocationMonitor.tryAttachDiscordSrv();
        attachWhitelistAutoAddHookOnce();
    }

    private void pollIdentityBanDiff() {
        if (!isEnabled() || identityRevocationMonitor == null || identityLookupService == null) {
            return;
        }
        LinkedHashSet<UUID> candidates = new LinkedHashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player != null) {
                candidates.add(player.getUniqueId());
            }
        }
        candidates.addAll(identityLookupService.trackedMcUuids());
        if (!candidates.isEmpty()) {
            identityRevocationMonitor.pollBanDiff(candidates);
        }
    }

    private String readEmojiGuildId() {
        String raw = getConfig().getString("emoji-guild-id", "");
        return raw == null ? "" : raw.strip();
    }

    private void warnIfMalformedEmojiGuildId(String guildId) {
        validateEmojiGuildIdWarning(guildId).ifPresent(getLogger()::warning);
    }

    static Optional<String> validateEmojiGuildIdWarning(String guildId) {
        if (guildId != null
                && !guildId.isEmpty()
                && !JdaEmojiCatalogLoader.isValidGuildSnowflake(guildId)) {
            return Optional.of(
                    "emoji-guild-id is malformed; emoji catalog disabled (fail-closed)");
        }
        return Optional.empty();
    }

    private Set<String> lookupMemberRoleIds(UUID minecraftUuid) {
        if (minecraftUuid == null || presenceLookup == null) {
            return Set.of();
        }
        DiscordLinkSource src = linkSource.get();
        if (src == null) {
            return Set.of();
        }
        String targetGuildId = emojiSync == null ? "" : emojiSync.emojiGuildId();
        return src.discordId(minecraftUuid)
                .map(discordId -> presenceLookup.lookupMemberRoleIds(discordId, targetGuildId))
                .orElse(Set.of());
    }

    /**
     * Refreshes the immutable map-chat config snapshots. Must run on the main thread (called from
     * {@code onEnable} and right after every {@code reloadConfig()}) so asynchronous web-chat RPC
     * threads only read volatile snapshots and never touch {@code getConfig()} directly.
     */
    private void refreshMapChatConfigSnapshots() {
        identityGuildId = readIdentityGuildId();
        mapChatMutedUuids = readMapChatMutedUuids();
        mapChatMutedDiscordIds = readMapChatMutedDiscordIds();
    }

    private Set<UUID> readMapChatMutedUuids() {
        LinkedHashSet<UUID> muted = new LinkedHashSet<>();
        for (String raw : getConfig().getStringList("map-chat.muted-uuids")) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                muted.add(UUID.fromString(raw.strip()));
            } catch (IllegalArgumentException ignored) {
                // Skip malformed muted UUID entries.
            }
        }
        return Set.copyOf(muted);
    }

    private Set<String> readMapChatMutedDiscordIds() {
        LinkedHashSet<String> muted = new LinkedHashSet<>();
        for (String raw : getConfig().getStringList("map-chat.muted-discord-ids")) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String value = raw.strip();
            if (LinkedChatFormatter.isSnowflake(value)) {
                muted.add(value);
            }
        }
        return Set.copyOf(muted);
    }

    private boolean isPlayerLinked(UUID minecraftUuid) {
        if (minecraftUuid == null) {
            return false;
        }
        DiscordLinkSource src = linkSource.get();
        return src != null && src.isLinked(minecraftUuid);
    }

    private void pollPresence() {
        DiscordLinkSource src = linkSource.get();
        if (src == null || presenceLookup == null || presenceBridge == null) {
            return;
        }
        List<PlayerDiscordLink> snapshot = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID minecraftUuid = player.getUniqueId();
            if (presencePrivacy != null && !presencePrivacy.isPublic(minecraftUuid)) {
                // Opted out: do not collect, and drop anything already cached.
                presenceBridge.clear(minecraftUuid);
                if (voiceTracker != null) {
                    voiceTracker.clear(minecraftUuid);
                }
                continue;
            }
            src.discordId(minecraftUuid)
                    .ifPresent(
                            discordId ->
                                    snapshot.add(
                                            new PlayerDiscordLink(minecraftUuid, discordId)));
        }
        if (snapshot.isEmpty()) {
            return;
        }
        runAsync(
                () -> {
                    for (PlayerDiscordLink link : snapshot) {
                        if (presencePrivacy != null && !presencePrivacy.isPublic(link.playerId())) {
                            presenceBridge.clear(link.playerId());
                            if (voiceTracker != null) {
                                voiceTracker.clear(link.playerId());
                            }
                            continue;
                        }
                        PresenceBridge.DiscordPresence presence =
                                presenceLookup
                                        .lookup(link.discordId())
                                        .map(PresenceBridge::normalize)
                                        .orElse(PresenceBridge.DiscordPresence.UNKNOWN);
                        presenceBridge.putObserved(
                                link.playerId(), link.discordId(), presence);
                        if (voiceStateEnabled && voiceTracker != null && voiceLookup != null) {
                            voiceTracker.putObserved(
                                    link.playerId(),
                                    VoiceStateTracker.fromProbe(
                                            voiceLookup.lookup(link.discordId())));
                        }
                    }
                });
    }

    private void registerPlaceholderExpansion() {
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") == null) {
            getLogger().info("PlaceholderAPI missing — TAB %fugudiscord_*% skipped");
            return;
        }
        try {
            boolean ok = new FuguDiscordExpansion(this).register();
            getLogger().info("PlaceholderAPI expansion fugudiscord registered=" + ok);
        } catch (NoClassDefFoundError | Exception ex) {
            getLogger().log(Level.WARNING, "PlaceholderAPI expansion failed", ex);
        }
    }

    private void tryAttachDiscordSrvLinkSource() {
        if (linkSource.get() instanceof DiscordSrvLinkSource) {
            return;
        }
        DiscordSrvLinkSource.tryCreate(getLogger())
                .ifPresent(
                        src -> {
                            linkSource.set(src);
                            getLogger().info("Attached DiscordSRV AccountLinkManager");
                            for (Player player : Bukkit.getOnlinePlayers()) {
                                if (usernameResolver != null) {
                                    usernameResolver.invalidate(player.getUniqueId());
                                }
                            }
                            if (linkRequired) {
                                registerLinkEnforcement();
                                for (Player player : Bukkit.getOnlinePlayers()) {
                                    if (graceKickListener != null) {
                                        graceKickListener.evaluateOnline(player);
                                    } else if (graceSeconds <= 0
                                            && linkGate != null
                                            && linkGate.evaluate(player.getUniqueId())
                                                    != DiscordLinkGate.Decision.ALLOW) {
                                        getLogger()
                                                .warning(
                                                        "Kicking unlinked player after late DiscordSRV attach: "
                                                                + player.getUniqueId());
                                        player.kick(
                                                Component.text(
                                                        HubTexts.LINK_KICK, NamedTextColor.RED));
                                    }
                                }
                            }
                            broadcastEmojiCatalogAsync();
                            attachWhitelistAutoAddHookOnce();
                        });
    }

    private WhitelistAutoAddService createWhitelistAutoAddService() {
        java.nio.file.Path dataPath = getDataFolder().toPath();
        WhitelistAutoAddService.LinkAuthority authority =
                WhitelistAutoAddService.discordSrvAuthority(
                        this::currentWhitelistLinkManager,
                        () ->
                                whitelistHookAttached
                                        && whitelistHookLinkManager != null
                                        && whitelistHookLinkManager == currentWhitelistLinkManager(),
                        whitelistGeneration::get);
        WhitelistAutoAddService.WhitelistPort whitelistPort =
                new WhitelistAutoAddService.WhitelistPort() {
                    @Override
                    public boolean isWhitelisted(UUID minecraftUuid) {
                        OfflinePlayer player = Bukkit.getOfflinePlayer(minecraftUuid);
                        return player != null && player.isWhitelisted();
                    }

                    @Override
                    public void setWhitelisted(UUID minecraftUuid, boolean whitelisted) {
                        OfflinePlayer player = Bukkit.getOfflinePlayer(minecraftUuid);
                        if (player != null) {
                            player.setWhitelisted(whitelisted);
                        }
                    }

                    @Override
                    public Set<UUID> snapshotWhitelistedUuids() {
                        LinkedHashSet<UUID> snapshot = new LinkedHashSet<>();
                        for (OfflinePlayer player : Bukkit.getWhitelistedPlayers()) {
                            if (player != null && player.getUniqueId() != null) {
                                snapshot.add(player.getUniqueId());
                            }
                        }
                        return snapshot;
                    }
                };
        WhitelistAutoAddService.HistoryPort historyPort =
                WhitelistAutoAddService.discordSrvHistoryPort(
                        this::currentWhitelistLinkManager,
                        this::currentDiscordSrvVersion,
                        this::whitelistAccountsAofPath,
                        dataPath.resolve(WhitelistAutoAddService.BASELINE_FILE_NAME));
        WhitelistAutoAddService.ExclusionsPort exclusionsPort =
                WhitelistAutoAddService.fileExclusionsPort(
                        dataPath.resolve(WhitelistAutoAddService.EXCLUSIONS_FILE_NAME));
        return new WhitelistAutoAddService(
                getLogger(),
                dataPath.resolve(WhitelistAutoAddService.STATE_FILE_NAME),
                () -> getConfig().getBoolean("whitelist-auto-add", false),
                authority,
                whitelistPort,
                historyPort,
                exclusionsPort);
    }

    private Object currentWhitelistLinkManager() {
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object plugin = srv.getMethod("getPlugin").invoke(null);
            if (plugin == null) {
                return null;
            }
            return plugin.getClass().getMethod("getAccountLinkManager").invoke(plugin);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return null;
        }
    }

    private String currentDiscordSrvVersion() {
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object plugin = srv.getMethod("getPlugin").invoke(null);
            if (plugin == null) {
                return "";
            }
            Object description = plugin.getClass().getMethod("getDescription").invoke(plugin);
            if (description == null) {
                return "";
            }
            Object version = description.getClass().getMethod("getVersion").invoke(description);
            return version == null ? "" : String.valueOf(version).strip();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return "";
        }
    }

    private java.nio.file.Path whitelistAccountsAofPath() {
        org.bukkit.plugin.Plugin srv = Bukkit.getPluginManager().getPlugin("DiscordSRV");
        return srv == null ? null : srv.getDataFolder().toPath().resolve("accounts.aof");
    }

    /**
     * Subscribes the account-linked hook once per DiscordSRV generation (guarded against double
     * subscription), establishes the AOF completeness baseline, and seeds already-linked accounts
     * as observed without writing the whitelist. When the link manager identity changes (DiscordSRV
     * generation switch) the old hook is unsubscribed and the new generation is subscribed and
     * seeded. Retried from the link-source attach and identity-hook timers; a failed seed is
     * retried within the same generation until it succeeds.
     */
    private void attachWhitelistAutoAddHookOnce() {
        WhitelistAutoAddService service = whitelistAutoAddService;
        if (service == null || !isEnabled()) {
            return;
        }
        if (Bukkit.getPluginManager().getPlugin("DiscordSRV") == null) {
            return;
        }
        Object manager = currentWhitelistLinkManager();
        if (manager == null) {
            return;
        }
        if (whitelistHookAttached) {
            if (manager == whitelistHookLinkManager) {
                if (!whitelistBaselineEstablished) {
                    whitelistBaselineEstablished = service.establishLinkBaseline();
                }
                if (!service.isSeeded()) {
                    seedWhitelistAutoAdd(manager, service);
                }
                return;
            }
            // Generation switch: drop the stale subscription and seeded state before attaching
            // the new generation (which re-establishes the baseline and re-seeds below).
            service.resetSeededForGeneration();
            unsubscribeWhitelistHookOnly();
        }
        Object hook = null;
        Object apiObj = null;
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            if (srv.getMethod("getPlugin").invoke(null) == null) {
                return;
            }
            apiObj = srv.getField("api").get(null);
            if (apiObj == null) {
                return;
            }
            DiscordAccountLinkedHook.Callbacks callbacks =
                    new DiscordAccountLinkedHook.Callbacks() {
                        @Override
                        public void onLinked(OfflinePlayer player, String discordId) {
                            if (player == null) {
                                return;
                            }
                            // Capture AOF + manager/generation evidence on this DiscordSRV
                            // thread, before scheduling: afterLink fires before the new AOF row
                            // is appended, and runSync would only happen after the append.
                            WhitelistAutoAddService.LinkEventSnapshot snapshot =
                                    captureWhitelistLinkSnapshot(player, discordId, service);
                            runSync(() -> service.onLinked(player, discordId, snapshot));
                        }

                        @Override
                        public void onUnlinked(UUID playerUuid) {
                            if (playerUuid == null) {
                                return;
                            }
                            runSync(() -> service.onUnlinked(playerUuid));
                        }
                    };
            Class<?> hookCls =
                    Class.forName("dev.fugu.discord.hub.link.DiscordAccountLinkedHook");
            hook =
                    hookCls.getConstructor(DiscordAccountLinkedHook.Callbacks.class)
                            .newInstance(callbacks);
            apiObj.getClass().getMethod("subscribe", Object.class).invoke(apiObj, hook);
            whitelistHookApi = apiObj;
            whitelistHook = hook;
            whitelistHookLinkManager = manager;
            whitelistHookAttached = true;
            whitelistGeneration.incrementAndGet();
            boolean baselineEstablished = service.establishLinkBaseline();
            whitelistBaselineEstablished = baselineEstablished;
            boolean seeded = seedWhitelistAutoAdd(manager, service);
            getLogger()
                    .info(
                            "Whitelist auto-add hook subscribed baseline="
                                    + baselineEstablished
                                    + " seeded="
                                    + seeded
                                    + " observed="
                                    + service.observedCount());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            // Never leave a half-subscribed hook behind after a failed attach.
            if (apiObj != null && hook != null) {
                try {
                    apiObj.getClass().getMethod("unsubscribe", Object.class).invoke(apiObj, hook);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                    // Best effort cleanup only.
                }
            }
            whitelistHookApi = null;
            whitelistHook = null;
            whitelistHookLinkManager = null;
            whitelistHookAttached = false;
            whitelistBaselineEstablished = false;
            getLogger()
                    .fine(
                            "Whitelist auto-add hook attach deferred: "
                                    + ex.getClass().getSimpleName());
        }
    }

    private boolean seedWhitelistAutoAdd(Object manager, WhitelistAutoAddService service) {
        boolean seeded = service.seedObserved(WhitelistAutoAddService.linkedUuidsOf(manager));
        if (!seeded) {
            getLogger()
                    .fine(
                            "Whitelist auto-add seed deferred (snapshot unavailable); will retry on next attach poll");
        }
        return seeded;
    }

    private WhitelistAutoAddService.LinkEventSnapshot captureWhitelistLinkSnapshot(
            OfflinePlayer player, String discordId, WhitelistAutoAddService service) {
        DiscordSrvLinkHistory.Result history = DiscordSrvLinkHistory.Result.unknown();
        try {
            UUID uuid = player.getUniqueId();
            if (uuid != null) {
                // Evaluated through the service's HistoryPort, which does not touch the
                // whitelist, durable auto-add state, or Bukkit scheduling from this thread.
                history = service.evaluateLinkHistory(uuid, discordId);
                if (history == null) {
                    history = DiscordSrvLinkHistory.Result.unknown();
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            history = DiscordSrvLinkHistory.Result.unknown();
        }
        return new WhitelistAutoAddService.LinkEventSnapshot(
                history, currentWhitelistLinkManager(), whitelistGeneration.get());
    }

    private void unsubscribeWhitelistHookOnly() {
        Object apiObj = whitelistHookApi;
        Object hook = whitelistHook;
        whitelistHookApi = null;
        whitelistHook = null;
        whitelistHookLinkManager = null;
        whitelistHookAttached = false;
        whitelistBaselineEstablished = false;
        if (apiObj == null || hook == null) {
            return;
        }
        try {
            apiObj.getClass().getMethod("unsubscribe", Object.class).invoke(apiObj, hook);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            getLogger().fine("Whitelist auto-add hook unsubscribe failed");
        }
    }

    private void detachWhitelistAutoAddHook() {
        unsubscribeWhitelistHookOnly();
        whitelistAutoAddService = null;
    }

    private void registerLinkEnforcement() {
        if (linkEnforcementRegistered) {
            return;
        }
        linkEnforcementRegistered = true;
        if (graceSeconds > 0) {
            graceKickListener =
                    new LinkGraceKickListener(
                            this,
                            getLogger(),
                            linkGate,
                            graceSeconds,
                            identityAdoptListener);
            getServer().getPluginManager().registerEvents(graceKickListener, this);
            getLogger().info("Link enforcement=graceKick seconds=" + graceSeconds);
        } else {
            getServer()
                    .getPluginManager()
                    .registerEvents(new RequiredLinkJoinListener(getLogger(), linkGate), this);
            getLogger().info("Link enforcement=preLoginDeny");
        }
    }

    private Optional<String> lookupDiscordUsername(UUID minecraftUuid) {
        return resolveDiscordUsername(
                minecraftUuid,
                linkSource.get(),
                getConfig()::getString,
                presenceLookup == null ? null : presenceLookup::lookupUsername);
    }

    private AllowlistDiscordLinkSource buildAllowlist() {
        AllowlistDiscordLinkSource allow = new AllowlistDiscordLinkSource();
        for (String entry : getConfig().getStringList("allowlist-links")) {
            int eq = entry.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            try {
                allow.put(
                        UUID.fromString(entry.substring(0, eq).trim()),
                        entry.substring(eq + 1).trim());
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Bad allowlist entry: " + entry);
            }
        }
        return allow;
    }

    @Override
    public void onDisable() {
        if (presenceViewService != null) {
            getServer()
                    .getServicesManager()
                    .unregister(TabDataSource.class, presenceViewService);
            presenceViewService = null;
        }
        // Unpublish the map chat SPI and drop its listeners before shutting anything else down.
        if (mapChatBridge != null) {
            try {
                getServer()
                        .getServicesManager()
                        .unregister(MapChatBridgeSpi.class, mapChatBridge);
            } catch (RuntimeException ignored) {
                // Already unregistered during shutdown.
            }
            try {
                mapChatBridge.clearAllListeners();
            } catch (RuntimeException ignored) {
                // Listener clearing is best-effort during shutdown.
            }
            mapChatBridge = null;
        }
        if (eventLogService != null) {
            try {
                eventLogService.handleShutdown();
            } catch (Throwable ex) {
                getLogger()
                        .fine(
                                "EventLog shutdown notify failed: "
                                        + ex.getClass().getSimpleName());
            }
            eventLogService = null;
        }
        if (eventLogSuppressor != null) {
            eventLogSuppressor.unsubscribe();
            eventLogSuppressor = null;
        }
        detachWhitelistAutoAddHook();
        if (gatewayEmojiSyncTask != null) {
            try {
                gatewayEmojiSyncTask.cancel();
            } catch (RuntimeException ignored) {
                // task already cancelled
            }
            gatewayEmojiSyncTask = null;
        }
        if (emojiBridge != null) {
            emojiBridge.unsubscribe();
            emojiBridge = null;
        }
        if (voiceFeed != null) {
            voiceFeed.unsubscribe();
            voiceFeed = null;
        }
        try {
            getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(this, DiscordEmojiWireCodec.CHANNEL);
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, NOTICE_CHANNEL);
        } catch (RuntimeException ex) {
            getLogger().log(Level.FINE, "Plugin channel unregister failed", ex);
        }
        if (chatSound != null) {
            chatSound.close();
            chatSound = null;
        }
        if (summarySent != null) {
            summarySent.flushSync();
            summarySent.close();
            summarySent = null;
        }
        if (absenceTracker != null) {
            absenceTracker.flushSync();
            absenceTracker.close();
            absenceTracker = null;
        }
        if (lifeLog != null) {
            getServer().getServicesManager().unregister(PlayerLifeLog.class, lifeLog);
            lifeLog.flushSync();
            lifeLog.close();
            lifeLog = null;
        }
        if (chatLog != null) {
            chatLog.flushSync();
            chatLog.close();
            chatLog = null;
        }
        if (kimiClient != null) {
            kimiClient.close();
            kimiClient = null;
        }
        if (identityHookTask != null) {
            try {
                identityHookTask.cancel();
            } catch (RuntimeException ignored) {
                // task already cancelled
            }
            identityHookTask = null;
        }
        if (identityBanPollTask != null) {
            try {
                identityBanPollTask.cancel();
            } catch (RuntimeException ignored) {
                // task already cancelled
            }
            identityBanPollTask = null;
        }
        if (identityRevocationMonitor != null) {
            identityRevocationMonitor.stop();
            identityRevocationMonitor = null;
        }
        if (identityLookupService != null) {
            getServer()
                    .getServicesManager()
                    .unregister(FuguIdentityLookupService.class, identityLookupService);
            identityLookupService = null;
        }
        if (identityRegistry != null) {
            try {
                identityRegistry.close();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "Identity registry close failed", ex);
            }
            identityRegistry = null;
        }
    }

    @Override
    public boolean onCommand(
            org.bukkit.command.CommandSender sender,
            org.bukkit.command.Command command,
            String label,
            String[] args) {
        if (command.getName().equalsIgnoreCase("matome")) {
            if (summaryCoordinator == null) {
                sender.sendMessage(HubTexts.SUMMARY_OFF);
                return true;
            }
            summaryCoordinator.matome(sender);
            return true;
        }
        if (command.getName().equalsIgnoreCase("discordstatus")) {
            return handleDiscordStatus(sender, args);
        }
        if (!command.getName().equalsIgnoreCase("fugudiscord")
                && !command.getName().equalsIgnoreCase("chatsound")) {
            return false;
        }
        if (command.getName().equalsIgnoreCase("chatsound")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(HubTexts.PLAYERS_ONLY);
                return true;
            }
            if (chatSound == null) {
                sender.sendMessage(HubTexts.CHAT_SOUND_UNAVAILABLE);
                return true;
            }
            boolean on = chatSound.toggle(player.getUniqueId());
            sender.sendMessage(on ? HubTexts.CHAT_SOUND_ON : HubTexts.CHAT_SOUND_OFF);
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            var srvPlugin = Bukkit.getPluginManager().getPlugin("DiscordSRV");
            boolean srv = srvPlugin != null && srvPlugin.isEnabled();
            DiscordLinkSource src = linkSource.get();
            int emojiCount = emojiSync != null ? emojiSync.catalogSize() : 0;
            boolean emojiGuildPinned = emojiSync != null && emojiSync.isEmojiGuildPinned();
            EventLogService.StatusSnapshot eventLogStatus =
                    eventLogService == null ? null : eventLogService.status();
            boolean eventLogEnabled = eventLogStatus != null && eventLogStatus.enabled();
            boolean eventLogReady = eventLogStatus != null && eventLogStatus.ready();
            sender.sendMessage(
                    "FuguDiscordHub chatRecent="
                            + (chatBridge == null ? 0 : chatBridge.recent().size())
                            + " linkRequired="
                            + linkRequired
                            + " discordSrv="
                            + srv
                            + " source="
                            + (src == null ? "?" : src.getClass().getSimpleName())
                            + " identityRevision="
                            + (identityAdopter == null ? "-" : identityAdopter.revision())
                            + " emojiCount="
                            + emojiCount
                            + " emojiGuildPinned="
                            + emojiGuildPinned
                            + " eventLogEnabled="
                            + eventLogEnabled
                            + " eventLogReady="
                            + eventLogReady);
            if (sender instanceof Player player && src != null) {
                sender.sendMessage(
                        "youLinked="
                                + src.isLinked(player.getUniqueId())
                                + " discordId="
                                + src.discordId(player.getUniqueId())
                                        .map(PresenceBridge::maskDiscordId)
                                        .orElse("-"));
                if (identityAdopter != null) {
                    var person = identityAdopter.resolveMinecraft(player.getUniqueId());
                    sender.sendMessage(
                            "personId=" + person.map(p -> p.value()).orElse("-"));
                }
                if (presenceBridge != null) {
                    sender.sendMessage(
                            "presence="
                                    + presenceBridge
                                            .get(player.getUniqueId())
                                            .map(e -> e.presence().name())
                                            .orElse("UNKNOWN"));
                }
                if (presencePrivacy != null) {
                    sender.sendMessage(
                            "presencePublic="
                                    + presencePrivacy.isPublic(player.getUniqueId())
                                    + " voice="
                                    + (voiceStateEnabled ? "on" : "off"));
                }
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("adopt")
                && sender instanceof Player player
                && identityAdoptListener != null) {
            var result = identityAdoptListener.adoptFor(player);
            sender.sendMessage(
                    "adopt outcome="
                            + result.outcome()
                            + " personId="
                            + (result.personId() == null ? "-" : result.personId().value())
                            + " revision="
                            + result.revision()
                            + " detail="
                            + result.detail());
            return true;
        }
        if (args[0].equalsIgnoreCase("presence")) {
            if (args.length >= 3
                    && args[1].equalsIgnoreCase("set")
                    && sender instanceof Player player) {
                DiscordLinkSource src = linkSource.get();
                String discordId =
                        src == null
                                ? null
                                : src.discordId(player.getUniqueId()).orElse(null);
                if (discordId == null) {
                    sender.sendMessage("not linked");
                    return true;
                }
                PresenceBridge.DiscordPresence p = PresenceBridge.parse(args[2]);
                presenceBridge.put(player.getUniqueId(), discordId, PresenceBridge.normalize(p));
                sender.sendMessage(
                        "presence set="
                                + presenceBridge
                                        .get(player.getUniqueId())
                                        .map(e -> e.presence().name())
                                        .orElse("UNKNOWN"));
                return true;
            }
            if (presenceBridge == null) {
                sender.sendMessage("presence unavailable");
                return true;
            }
            int n = 0;
            for (PresenceBridge.Entry e : presenceBridge.snapshot()) {
                if (presencePrivacy != null && !presencePrivacy.isPublic(e.minecraftUuid())) {
                    sender.sendMessage(e.minecraftUuid() + " discord=hidden presence=HIDDEN");
                    n++;
                    continue;
                }
                sender.sendMessage(
                        e.minecraftUuid()
                                + " discord="
                                + e.maskedDiscordId()
                                + " "
                                + e.presence()
                                + " vc="
                                + (voiceTracker == null
                                        ? "UNKNOWN"
                                        : voiceTracker
                                                .get(e.minecraftUuid())
                                                .map(v -> v.state().name())
                                                .orElse("UNKNOWN")));
                n++;
            }
            if (n == 0) {
                sender.sendMessage(
                        "presence cache empty (wait for poll or /fugudiscord presence set)");
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("catchup")) {
            if (catchUpStub == null) {
                sender.sendMessage("catch-up unavailable");
                return true;
            }
            for (String line : catchUpStub.render()) {
                sender.sendMessage(line);
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("inject-event") && args.length >= 3) {
            return injectEvent(sender, args);
        }
        if (args[0].equalsIgnoreCase("inject-emoji")) {
            return handleInjectEmoji(sender, args);
        }
        if (args[0].equalsIgnoreCase("emoji")) {
            return handleEmojiAdmin(sender, args);
        }
        if (args[0].equalsIgnoreCase("eventlog")) {
            return handleEventLogAdmin(sender, args);
        }
        if (args[0].equalsIgnoreCase("inject") && args.length >= 3) {
            String user = args[1];
            String msg = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
            chatBridge.publish(
                    BidirectionalChatBridge.Direction.DISCORD_TO_MINECRAFT, user, msg);
            sender.sendMessage("injected Discord→MC from " + user);
            return true;
        }
        if (args[0].equalsIgnoreCase("summary")) {
            return handleSummary(sender, args);
        }
        sender.sendMessage(
                "/fugudiscord <status|adopt|presence [set <online|idle|dnd|offline>]|catchup|inject|inject-emoji|inject-event|emoji reload|eventlog <status|reload>|summary>");
        return true;
    }

    private boolean handleEmojiAdmin(org.bukkit.command.CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.discord.admin")) {
            sender.sendMessage("permission denied");
            return true;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("reload")) {
            reloadConfig();
            refreshMapChatConfigSnapshots();
            String nextGuildId = readEmojiGuildId();
            warnIfMalformedEmojiGuildId(nextGuildId);
            EmojiSyncController.RefreshTicket ticket = emojiSync.beginReload(nextGuildId);
            boolean pinned = !nextGuildId.isEmpty();
            runAsync(
                    () ->
                            refreshEmojiCatalog(
                                    true,
                                    ticket,
                                    result ->
                                            runSync(
                                                    () ->
                                                            sender.sendMessage(
                                                                    formatEmojiReloadReply(
                                                                            result, pinned)))));
            return true;
        }
        sender.sendMessage("/fugudiscord emoji reload");
        return true;
    }

    static String formatEmojiReloadReply(
            EmojiSyncController.EmojiRefreshResult result, boolean pinned) {
        if (result.applied()) {
            return "reloaded emoji catalog count=" + result.count() + " pinned=" + pinned;
        }
        if (!result.loadedPresent() && !result.superseded()) {
            return "emoji reload pending (Discord JDA not ready yet; pinned=" + pinned + ")";
        }
        return "emoji reload superseded (pinned=" + pinned + ")";
    }

    private boolean handleEventLogAdmin(org.bukkit.command.CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.discord.admin")) {
            sender.sendMessage("permission denied");
            return true;
        }
        if (eventLogService == null) {
            sender.sendMessage("eventLog unavailable");
            return true;
        }
        if (args.length < 2 || args[1].equalsIgnoreCase("status")) {
            sender.sendMessage(eventLogService.status().formatAdminSummary());
            return true;
        }
        if (args[1].equalsIgnoreCase("reload")) {
            reloadConfig();
            refreshMapChatConfigSnapshots();
            EventLogConfig next = EventLogConfig.fromSection(getConfig());
            EventLogService.ReloadResult result = eventLogService.reload(next);
            sender.sendMessage(result.formatAdminReply());
            return true;
        }
        sender.sendMessage("/fugudiscord eventlog <status|reload>");
        return true;
    }

    private boolean handleInjectEmoji(org.bukkit.command.CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.discord.admin")) {
            sender.sendMessage("permission denied");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("/fugudiscord inject-emoji <name> <id> [animated]");
            return true;
        }
        String name = args[1].strip();
        String id = args[2].strip();
        boolean animated = args.length >= 4 && Boolean.parseBoolean(args[3]);
        int count = emojiSync.injectEmoji(name, id, animated);
        if (count < 0) {
            sender.sendMessage("invalid emoji name or id");
            return true;
        }
        broadcastEmojiCatalogAsync();
        syncEmojiCatalogToMediaGatewayAsync();
        DiscordHubMapChatBridge bridge = mapChatBridge;
        if (bridge != null) {
            bridge.notifyEmojiCatalogUpdated();
        }
        sender.sendMessage("injected emoji :" + name + ": count=" + count);
        return true;
    }

    private boolean handleSummary(org.bukkit.command.CommandSender sender, String[] args) {
        if (summaryLimits == null) {
            sender.sendMessage(HubTexts.SUMMARY_OFF);
            return true;
        }
        if (args.length >= 3 && args[1].equalsIgnoreCase("threshold-minutes")) {
            Integer minutes = parseNonNegative(args[2]);
            if (minutes == null || minutes > 100_000) {
                sender.sendMessage("数字で指定してください");
                return true;
            }
            summaryLimits.setOfflineMinutes(minutes);
            sender.sendMessage(HubTexts.summaryThresholdSet(minutes));
            return true;
        }
        if (args.length >= 3 && args[1].equalsIgnoreCase("min-messages")) {
            Integer count = parseNonNegative(args[2]);
            if (count == null || count > 100_000) {
                sender.sendMessage("数字で指定してください");
                return true;
            }
            summaryLimits.setMinMessages(count);
            sender.sendMessage(HubTexts.summaryMinMessagesSet(count));
            return true;
        }
        boolean keyPresent = kimiClient != null || KimiKey.read(kimiKeyPath).isPresent();
        int lines = chatLog == null ? 0 : chatLog.lines(System.currentTimeMillis()).size();
        sender.sendMessage(
                HubTexts.summaryStatus(
                        summaryLimits.configEnabled() && keyPresent,
                        keyPresent,
                        lines,
                        summaryLimits.offlineMinutes(),
                        summaryLimits.minMessages()));
        return true;
    }

    private static Integer parseNonNegative(String raw) {
        try {
            int value = Integer.parseInt(raw);
            return value < 0 ? null : value;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void startChatSummary() {
        kimiKeyPath = resolveKimiKeyPath();
        voiceChannelIds = voiceChannelIds();
        int offlineHours =
                Math.max(0, Math.min(24 * 365, getConfig().getInt("summary-offline-hours", 1)));
        summaryLimits =
                new SummaryLimits(
                        getConfig().getBoolean("summary-enabled", true),
                        offlineHours * 60,
                        Math.max(0, getConfig().getInt("summary-min-messages", 10)),
                        Math.max(0, getConfig().getInt("summary-delay-seconds", 5)),
                        Math.max(0, getConfig().getInt("summary-rate-limit-minutes", 10)),
                        Math.max(0, getConfig().getInt("summary-cache-minutes", 30)),
                        Math.max(200, getConfig().getInt("summary-max-input-chars", 8000)));
        java.nio.file.Path data = getDataFolder().toPath();
        int logHours = Math.max(1, getConfig().getInt("chat-log-hours", 24));
        int logBytes = Math.max(256, getConfig().getInt("chat-log-max-bytes", 524288));
        chatLog = new ChatLog(data.resolve("chat-log.tsv"), logHours, logBytes, getLogger(), true);
        chatLog.compact(System.currentTimeMillis());
        lifeLog =
                new LifeLog(
                        data.resolve("life-log.tsv"),
                        logHours,
                        logBytes,
                        enabledLifeKinds(),
                        getLogger(),
                        true);
        lifeLog.compact(System.currentTimeMillis());
        getServer()
                .getServicesManager()
                .register(PlayerLifeLog.class, lifeLog, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(new AdvancementLifeListener(lifeLog), this);
        voiceFeed = new SummaryVoiceFeed(getLogger(), voiceChannelIds, publicChat());
        absenceTracker = new AbsenceTracker(data.resolve("last-quit.tsv"), getLogger(), true);
        absenceTracker.load();
        summarySent = new SummarySent(data.resolve("summary-sent.tsv"), getLogger(), true);
        summarySent.load();
        ChatSummaryService service =
                new ChatSummaryService(
                        chatLog,
                        lifeLog,
                        summarySent,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        summaryLimits,
                        this::summaryModel,
                        System::currentTimeMillis,
                        this::runAsync);
        summaryCoordinator = new SummaryCoordinator(this, absenceTracker, service, summaryLimits);
        getServer().getPluginManager().registerEvents(summaryCoordinator, this);
        // B-239 probe: peek at the automatic-summary conditions only; never generate or record.
        ChatSummaryProbe summaryProbe =
                playerId -> {
                    try {
                        return playerId != null
                                && service.hasPendingAuto(playerId, absenceTracker.lastQuit(playerId));
                    } catch (RuntimeException ignored) {
                        return false;
                    }
                };
        getServer()
                .getServicesManager()
                .register(ChatSummaryProbe.class, summaryProbe, this, ServicePriority.Normal);
        summaryModel();
    }

    private Set<String> voiceChannelIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String raw : getConfig().getStringList("summary-voice-text-channel-ids")) {
            if (raw != null && !raw.isBlank()) {
                ids.add(raw.strip());
            }
        }
        return Set.copyOf(ids);
    }

    private Set<LifeKind> enabledLifeKinds() {
        EnumSet<LifeKind> kinds = EnumSet.noneOf(LifeKind.class);
        if (getConfig().getBoolean("summary-event-ticket", true)) {
            kinds.add(LifeKind.TICKET);
        }
        if (getConfig().getBoolean("summary-event-gacha-rare", true)) {
            kinds.add(LifeKind.GACHA_RARE);
        }
        if (getConfig().getBoolean("summary-event-achievement", true)) {
            kinds.add(LifeKind.ACHIEVEMENT);
        }
        if (getConfig().getBoolean("summary-event-auction-won", true)) {
            kinds.add(LifeKind.AUCTION_WON);
        }
        if (getConfig().getBoolean("summary-event-craft-epic", true)) {
            kinds.add(LifeKind.CRAFT_EPIC);
        }
        return kinds;
    }

    private boolean injectEvent(org.bukkit.command.CommandSender sender, String[] args) {
        LifeKind kind;
        try {
            kind = LifeKind.valueOf(args[1].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            sender.sendMessage("種類は TICKET GACHA_RARE ACHIEVEMENT AUCTION_WON CRAFT_EPIC");
            return true;
        }
        if (lifeLog == null || !lifeLog.enabled(kind)) {
            sender.sendMessage("その出来事はオフです");
            return true;
        }
        String text = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
        UUID id = sender instanceof Player player ? player.getUniqueId() : new UUID(0L, 0L);
        lifeLog.record(id, kind, text, System.currentTimeMillis());
        sender.sendMessage("injected event " + kind.name());
        return true;
    }

    private void tryHookVoice() {
        if (voiceHooked || voiceFeed == null) {
            return;
        }
        if (Bukkit.getPluginManager().getPlugin("DiscordSRV") == null) {
            if (!voiceWaitLogged) {
                voiceWaitLogged = true;
                getLogger()
                        .info(
                                "summary vc waiting: DiscordSRV is not loaded. mc and linked Discord stay on.");
            }
            return;
        }
        try {
            voiceHooked = voiceFeed.trySubscribe();
        } catch (Throwable ex) {
            voiceHooked = true;
            Throwable shown = ex.getCause() == null ? ex : ex.getCause();
            getLogger()
                    .info(
                            "summary vc skipped: "
                                    + shown.getClass().getSimpleName()
                                    + ". mc and dc stay on.");
        }
    }

    private SummaryModel summaryModel() {
        if (summaryLimits == null || !summaryLimits.configEnabled()) {
            logSummaryOff("config");
            return null;
        }
        if (kimiClient != null) {
            return kimiClient;
        }
        Optional<String> key = KimiKey.read(kimiKeyPath);
        if (key.isEmpty()) {
            logSummaryOff("kimi key file missing or empty");
            return null;
        }
        kimiClient =
                KimiSummaryClient.open(
                        key.get(),
                        getConfig().getString("kimi-base-url", "https://api.moonshot.ai/v1"),
                        getConfig().getString("kimi-model", "kimi-k2.7-code"),
                        Duration.ofSeconds(
                                Math.max(1, getConfig().getInt("kimi-timeout-seconds", 120))),
                        getLogger());
        getLogger().info("chat summary on");
        return kimiClient;
    }

    private void logSummaryOff(String why) {
        if (summaryAvailabilityLogged) {
            return;
        }
        summaryAvailabilityLogged = true;
        getLogger().info("chat summary off (" + why + ")");
    }

    private java.nio.file.Path resolveKimiKeyPath() {
        String configured = getConfig().getString("kimi-api-key-file", "kimi-api-key.txt");
        if (configured == null || configured.isBlank()) {
            configured = "kimi-api-key.txt";
        }
        java.nio.file.Path path = java.nio.file.Path.of(configured);
        if (path.isAbsolute()) {
            return path;
        }
        return getDataFolder().toPath().resolve(configured);
    }

    private PublicChatSink publicChat() {
        return (source, sender, message, epochMillis) -> {
            if (chatLog != null) {
                chatLog.append(source, sender, message, epochMillis);
            }
        };
    }

    private void tryHookEmoji() {
        if (emojiHooked || emojiGaveUp || emojiBridge == null) {
            return;
        }
        if (Bukkit.getPluginManager().getPlugin("DiscordSRV") == null) {
            return;
        }
        try {
            emojiHooked = emojiBridge.trySubscribe();
            if (emojiHooked) {
                getLogger().info("emoji hook subscribed");
                runAsync(this::refreshEmojiCatalog);
            }
        } catch (Throwable ex) {
            emojiGaveUp = true;
            Throwable shown = ex.getCause() == null ? ex : ex.getCause();
            getLogger().info("emoji hook unavailable " + shown.getClass().getSimpleName());
        }
    }

    private void tryHookEventLog() {
        final EventLogService svc = this.eventLogService;
        if (svc == null) {
            return;
        }
        if (!eventLogHooked
                && !eventLogGaveUp
                && eventLogSuppressor != null
                && Bukkit.getPluginManager().getPlugin("DiscordSRV") != null) {
            try {
                eventLogHooked = eventLogSuppressor.trySubscribe();
                if (eventLogHooked) {
                    getLogger().info("eventlog hook subscribed");
                }
            } catch (Throwable ex) {
                eventLogGaveUp = true;
                Throwable shown = ex.getCause() == null ? ex : ex.getCause();
                getLogger().info("eventlog hook unavailable " + shown.getClass().getSimpleName());
            }
        }
        if (svc.needsDiscordPoll() && eventLogPollInFlight.compareAndSet(false, true)) {
            runAsync(
                    () -> {
                        try {
                            svc.onDiscordReadyOrPoll();
                        } finally {
                            eventLogPollInFlight.set(false);
                        }
                    });
        }
    }

    private void refreshEmojiCatalog() {
        if (emojiSync == null) {
            return;
        }
        refreshEmojiCatalog(false, emojiSync.beginScheduledRefresh(), null);
    }

    private void refreshEmojiCatalog(
            boolean forceSync,
            EmojiSyncController.RefreshTicket ticket,
            Consumer<EmojiSyncController.EmojiRefreshResult> onComplete) {
        if (emojiSync == null || emojiCatalog == null) {
            if (onComplete != null) {
                onComplete.accept(
                        new EmojiSyncController.EmojiRefreshResult(
                                false, false, false, false, false, 0));
            }
            return;
        }
        emojiSync.executeRefresh(
                forceSync,
                ticket,
                JdaEmojiCatalogLoader::tryLoadEntries,
                count -> {
                    getLogger().info("emoji catalog count=" + count);
                    broadcastEmojiCatalogAsync();
                    DiscordHubMapChatBridge bridge = mapChatBridge;
                    if (bridge != null) {
                        bridge.notifyEmojiCatalogUpdated();
                    }
                },
                this::syncEmojiCatalogToMediaGatewayAsync,
                onComplete);
    }

    private void broadcastEmojiCatalogAsync() {
        Runnable collectAndPush =
                () -> {
                    for (Player player : Bukkit.getOnlinePlayers()) {
                        if (player.getListeningPluginChannels()
                                .contains(DiscordEmojiWireCodec.CHANNEL)) {
                            pushEmojiCatalogAsync(player);
                        }
                    }
                };
        if (Bukkit.isPrimaryThread()) {
            if (isEnabled()) {
                collectAndPush.run();
            }
        } else {
            runSync(collectAndPush);
        }
    }

    private void pushEmojiCatalogAsync(Player player) {
        if (player == null || !player.isOnline() || emojiCatalog == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        boolean animatedDefault = getConfig().getBoolean("emoji-animated-default", true);
        int maxFps =
                clampEmojiMaxFps(
                        getConfig().getInt("emoji-max-fps", DiscordEmojiWireCodec.DEFAULT_MAX_FPS));
        int maxFrames =
                clampEmojiMaxFrames(
                        getConfig()
                                .getInt(
                                        "emoji-max-frames",
                                        DiscordEmojiWireCodec.DEFAULT_MAX_FRAMES));
        runAsync(
                () -> {
                    Set<String> roles = lookupMemberRoleIds(playerId);
                    boolean linked = isPlayerLinked(playerId);
                    byte[] packet;
                    try {
                        DiscordEmojiWireCodec.CatalogPayload payload =
                                DiscordEmojiWireCodec.buildPayload(
                                        emojiCatalog,
                                        roles,
                                        linked,
                                        animatedDefault,
                                        maxFps,
                                        maxFrames);
                        packet = DiscordEmojiWireCodec.encode(payload);
                    } catch (RuntimeException ex) {
                        getLogger()
                                .log(
                                        Level.WARNING,
                                        "Failed to encode emoji catalog payload",
                                        ex);
                        return;
                    }
                    runSync(
                            () -> {
                                Player target = Bukkit.getPlayer(playerId);
                                if (target != null
                                        && target.isOnline()
                                        && target.getListeningPluginChannels()
                                                .contains(DiscordEmojiWireCodec.CHANNEL)) {
                                    target.sendPluginMessage(
                                            this, DiscordEmojiWireCodec.CHANNEL, packet);
                                }
                            });
                });
    }

    static int clampEmojiMaxFps(int configured) {
        return Math.max(1, Math.min(DiscordEmojiWireCodec.DEFAULT_MAX_FPS, configured));
    }

    static int clampEmojiMaxFrames(int configured) {
        return Math.max(1, Math.min(DiscordEmojiWireCodec.DEFAULT_MAX_FRAMES, configured));
    }

    record GatewayEmojiSnapshot(String version, Map<String, Boolean> idToAnimated) {}

    static GatewayEmojiSnapshot snapshotEmojiCatalogForGateway(EmojiCatalog catalog) {
        if (catalog == null) {
            return new GatewayEmojiSnapshot("empty", Map.of());
        }
        Map<String, Boolean> idToAnimated = new LinkedHashMap<>();
        for (EmojiCatalog.Entry entry : catalog.all()) {
            if (entry != null && entry.id() != null) {
                idToAnimated.put(entry.id(), entry.animated());
            }
        }
        return new GatewayEmojiSnapshot(
                catalog.catalogVersion(), Collections.unmodifiableMap(idToAnimated));
    }

    static boolean shouldSyncAfterRefresh(boolean changed, boolean nonEmpty) {
        return changed || nonEmpty;
    }

    static boolean shouldSyncGatewayCatalog(
            boolean nonEmpty,
            String version,
            String lastSyncedVersion,
            long lastSuccessMs,
            long nowMs) {
        return shouldSyncGatewayCatalog(
                nonEmpty, version, lastSyncedVersion, lastSuccessMs, nowMs, false);
    }

    static boolean shouldSyncGatewayCatalog(
            boolean nonEmpty,
            String version,
            String lastSyncedVersion,
            long lastSuccessMs,
            long nowMs,
            boolean pending) {
        if (version == null || version.isEmpty()) {
            return false;
        }
        if (pending) {
            return true;
        }
        if (!nonEmpty) {
            return lastSyncedVersion != null
                    && !lastSyncedVersion.isEmpty()
                    && !version.equals(lastSyncedVersion);
        }
        if (!version.equals(lastSyncedVersion)) {
            return true;
        }
        return lastSuccessMs <= 0L || (nowMs - lastSuccessMs) >= GATEWAY_EMOJI_HEARTBEAT_MS;
    }

    private void checkGatewayEmojiCatalogSync() {
        if (!isEnabled() || emojiSync == null) {
            return;
        }
        if (emojiSync.shouldSyncGateway(System.currentTimeMillis())) {
            syncEmojiCatalogToMediaGatewayAsync();
        }
    }

    private void syncEmojiCatalogToMediaGatewayAsync() {
        if (!isEnabled() || emojiSync == null) {
            return;
        }
        EmojiSyncController.GatewaySyncTicket ticket = emojiSync.snapshotForGatewaySync();
        runAsync(
                () ->
                        runGatewaySyncAttempt(
                                resolveMediaBridgePlugin(),
                                ticket.snapshot(),
                                (version, nowMs) ->
                                        emojiSync.recordGatewaySyncSuccess(ticket, nowMs),
                                System::currentTimeMillis));
    }

    static final class EmojiSyncController {
        record RefreshTicket(long epoch, String targetGuildId) {}

        record EmojiRefreshResult(
                boolean applied,
                boolean loadedPresent,
                boolean superseded,
                boolean changed,
                boolean nonEmpty,
                int count) {}

        record GatewaySyncTicket(long seq, GatewayEmojiSnapshot snapshot) {}

        private final EmojiCatalog emojiCatalog;
        private final Object emojiCatalogLock = new Object();
        private final AtomicLong emojiRefreshEpoch = new AtomicLong();
        private long appliedRefreshEpoch = 0L;
        private volatile String emojiGuildId;

        private final Object gatewaySyncLock = new Object();
        private final AtomicLong gatewaySyncSeq = new AtomicLong();
        private long appliedGatewaySyncSeq = 0L;
        private volatile String lastGatewaySyncedVersion = "";
        private volatile long lastGatewaySyncSuccessMs = 0L;
        private volatile boolean gatewaySyncPending = false;

        EmojiSyncController(EmojiCatalog emojiCatalog, String initialEmojiGuildId) {
            this.emojiCatalog = Objects.requireNonNull(emojiCatalog, "emojiCatalog");
            this.emojiGuildId = initialEmojiGuildId == null ? "" : initialEmojiGuildId;
        }

        Object emojiCatalogLock() {
            return emojiCatalogLock;
        }

        String emojiGuildId() {
            return emojiGuildId;
        }

        boolean isEmojiGuildPinned() {
            return !emojiGuildId.isEmpty();
        }

        int catalogSize() {
            synchronized (emojiCatalogLock) {
                return emojiCatalog.all().size();
            }
        }

        long appliedRefreshEpoch() {
            synchronized (emojiCatalogLock) {
                return appliedRefreshEpoch;
            }
        }

        String lastGatewaySyncedVersion() {
            synchronized (gatewaySyncLock) {
                return lastGatewaySyncedVersion;
            }
        }

        long lastGatewaySyncSuccessMs() {
            synchronized (gatewaySyncLock) {
                return lastGatewaySyncSuccessMs;
            }
        }

        boolean isGatewaySyncPending() {
            synchronized (gatewaySyncLock) {
                return gatewaySyncPending;
            }
        }

        RefreshTicket beginScheduledRefresh() {
            synchronized (emojiCatalogLock) {
                return new RefreshTicket(emojiRefreshEpoch.incrementAndGet(), emojiGuildId);
            }
        }

        RefreshTicket beginReload(String nextGuildId) {
            synchronized (emojiCatalogLock) {
                this.emojiGuildId = nextGuildId == null ? "" : nextGuildId;
                return new RefreshTicket(emojiRefreshEpoch.incrementAndGet(), this.emojiGuildId);
            }
        }

        EmojiRefreshResult executeRefresh(
                boolean forceSync,
                RefreshTicket ticket,
                Function<String, Optional<List<EmojiCatalog.Entry>>> loader,
                IntConsumer onBroadcast,
                Runnable onGatewaySync,
                Consumer<EmojiRefreshResult> onComplete) {
            Optional<List<EmojiCatalog.Entry>> loaded = loader.apply(ticket.targetGuildId());
            EmojiRefreshResult result = applyRefresh(ticket, forceSync, loaded);
            if (result.applied()) {
                if (result.changed() || forceSync) {
                    if (onBroadcast != null) {
                        onBroadcast.accept(result.count());
                    }
                }
                if (forceSync || shouldSyncAfterRefresh(result.changed(), result.nonEmpty())) {
                    if (onGatewaySync != null) {
                        onGatewaySync.run();
                    }
                }
            }
            if (onComplete != null) {
                onComplete.accept(result);
            }
            return result;
        }

        EmojiRefreshResult applyRefresh(
                RefreshTicket ticket,
                boolean forceSync,
                Optional<List<EmojiCatalog.Entry>> loaded) {
            boolean changed = false;
            boolean nonEmpty = false;
            boolean applied = false;
            boolean superseded = false;
            boolean loadedPresent = loaded != null && loaded.isPresent();
            int count;
            synchronized (emojiCatalogLock) {
                long latestEpoch = emojiRefreshEpoch.get();
                if (ticket.epoch() < appliedRefreshEpoch
                        || ticket.epoch() < latestEpoch
                        || !Objects.equals(ticket.targetGuildId(), emojiGuildId)) {
                    superseded = true;
                    count = emojiCatalog.all().size();
                    nonEmpty = count > 0;
                } else if (loadedPresent) {
                    appliedRefreshEpoch = ticket.epoch();
                    String prevVersion = emojiCatalog.catalogVersion();
                    emojiCatalog.replace(loaded.get());
                    changed = !emojiCatalog.catalogVersion().equals(prevVersion);
                    count = emojiCatalog.all().size();
                    nonEmpty = count > 0;
                    applied = true;
                } else {
                    count = emojiCatalog.all().size();
                    nonEmpty = count > 0;
                }
            }
            if (applied && (changed || forceSync)) {
                markGatewaySyncPending();
            }
            return new EmojiRefreshResult(
                    applied, loadedPresent, superseded, changed, nonEmpty, count);
        }

        int injectEmoji(String name, String id, boolean animated) {
            int count;
            synchronized (emojiCatalogLock) {
                long injectEpoch = emojiRefreshEpoch.incrementAndGet();
                count = injectEmojiIntoCatalog(emojiCatalog, name, id, animated);
                if (count >= 0) {
                    appliedRefreshEpoch = injectEpoch;
                }
            }
            if (count >= 0) {
                markGatewaySyncPending();
            }
            return count;
        }

        void markGatewaySyncPending() {
            synchronized (gatewaySyncLock) {
                gatewaySyncPending = true;
                appliedGatewaySyncSeq =
                        Math.max(appliedGatewaySyncSeq, gatewaySyncSeq.incrementAndGet());
            }
        }

        boolean shouldSyncGateway(long nowMs) {
            final boolean nonEmpty;
            final String version;
            synchronized (emojiCatalogLock) {
                nonEmpty = !emojiCatalog.all().isEmpty();
                version = emojiCatalog.catalogVersion();
            }
            synchronized (gatewaySyncLock) {
                return shouldSyncGatewayCatalog(
                        nonEmpty,
                        version,
                        lastGatewaySyncedVersion,
                        lastGatewaySyncSuccessMs,
                        nowMs,
                        gatewaySyncPending);
            }
        }

        GatewaySyncTicket snapshotForGatewaySync() {
            synchronized (emojiCatalogLock) {
                GatewayEmojiSnapshot snapshot = snapshotEmojiCatalogForGateway(emojiCatalog);
                long seq = gatewaySyncSeq.incrementAndGet();
                return new GatewaySyncTicket(seq, snapshot);
            }
        }

        boolean recordGatewaySyncSuccess(GatewaySyncTicket ticket, long nowMs) {
            if (ticket == null || ticket.snapshot() == null) {
                return false;
            }
            synchronized (gatewaySyncLock) {
                if (ticket.seq() < appliedGatewaySyncSeq) {
                    return false;
                }
                String currentVersion = emojiCatalog.catalogVersion();
                if (!Objects.equals(ticket.snapshot().version(), currentVersion)) {
                    return false;
                }
                appliedGatewaySyncSeq = ticket.seq();
                lastGatewaySyncedVersion = ticket.snapshot().version();
                lastGatewaySyncSuccessMs = nowMs;
                gatewaySyncPending = false;
                return true;
            }
        }
    }

    static CompletableFuture<Boolean> runGatewaySyncAttempt(
            Object mediaBridgePlugin,
            GatewayEmojiSnapshot snapshot,
            BiConsumer<String, Long> onSuccess,
            LongSupplier clock) {
        return invokeMediaBridgeEmojiSync(
                        mediaBridgePlugin, snapshot.version(), snapshot.idToAnimated())
                .whenComplete(
                        (ok, err) -> {
                            if (err == null && Boolean.TRUE.equals(ok) && onSuccess != null) {
                                onSuccess.accept(snapshot.version(), clock.getAsLong());
                            }
                        });
    }

    private static Object resolveMediaBridgePlugin() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getPluginManager().getPlugin("FuguMediaBridge");
        } catch (Throwable ignored) {
            return null;
        }
    }

    static CompletableFuture<Boolean> invokeMediaBridgeEmojiSync(
            Object mediaBridgePlugin, String version, Map<String, Boolean> idToAnimated) {
        if (mediaBridgePlugin == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (mediaBridgePlugin instanceof org.bukkit.plugin.Plugin plugin && !plugin.isEnabled()) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            Method sync =
                    mediaBridgePlugin
                            .getClass()
                            .getMethod("syncEmojiCatalog", String.class, Map.class);
            Object result = sync.invoke(mediaBridgePlugin, version, idToAnimated);
            if (result instanceof CompletableFuture<?> future) {
                return future.handle((val, err) -> err == null && Boolean.TRUE.equals(val));
            }
            return CompletableFuture.completedFuture(false);
        } catch (Throwable ignored) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private void runSync(Runnable task) {
        if (!isEnabled() || task == null) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(this, task);
        } catch (IllegalPluginAccessException ignored) {
        }
    }

    private void runLater(Runnable task, long delayTicks) {
        if (!isEnabled() || task == null) {
            return;
        }
        try {
            Bukkit.getScheduler().runTaskLater(this, task, delayTicks);
        } catch (IllegalPluginAccessException ignored) {
        }
    }

    private void runAsync(Runnable task) {
        if (!isEnabled() || task == null) {
            return;
        }
        try {
            Bukkit.getScheduler().runTaskAsynchronously(this, task);
        } catch (IllegalPluginAccessException ignored) {
        }
    }

    public BidirectionalChatBridge chatBridge() {
        return chatBridge;
    }

    public DiscordHubMapChatBridge mapChatBridge() {
        return mapChatBridge;
    }

    public DiscordLinkGate linkGate() {
        return linkGate;
    }

    public LinkIdentityAdopter identityAdopter() {
        return identityAdopter;
    }

    public DiscordHubIdentityLookupService identityLookupService() {
        return identityLookupService;
    }

    public IdentityRevocationMonitor identityRevocationMonitor() {
        return identityRevocationMonitor;
    }

    public PresenceBridge presenceBridge() {
        return presenceBridge;
    }

    public PresencePrivacyStore presencePrivacy() {
        return presencePrivacy;
    }

    public VoiceStateTracker voiceTracker() {
        return voiceTracker;
    }

    private boolean handleDiscordStatus(
            org.bukkit.command.CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(HubTexts.PLAYERS_ONLY);
            return true;
        }
        if (presencePrivacy == null) {
            sender.sendMessage(HubTexts.PRESENCE_UNAVAILABLE);
            return true;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        UUID minecraftUuid = player.getUniqueId();
        switch (sub) {
            case "toggle" -> {
                boolean nextPublic = !presencePrivacy.isPublic(minecraftUuid);
                if (!presencePrivacy.setPublic(minecraftUuid, nextPublic)) {
                    sender.sendMessage(HubTexts.PRESENCE_SAVE_FAILED);
                    return true;
                }
                if (!nextPublic) {
                    // Drop collected values immediately; the next poll will skip this player.
                    presenceBridge.clear(minecraftUuid);
                    if (voiceTracker != null) {
                        voiceTracker.clear(minecraftUuid);
                    }
                }
                sender.sendMessage(HubTexts.presenceVisibility(nextPublic));
            }
            case "status" ->
                    sender.sendMessage(
                            HubTexts.presenceStatus(
                                    presencePrivacy.isPublic(minecraftUuid),
                                    presencePrivacy.isCorrupt()));
            default -> sender.sendMessage(HubTexts.PRESENCE_USAGE);
        }
        return true;
    }

    public EventLogService eventLogService() {
        return eventLogService;
    }

    private static final class LazyEventLogSender implements EventLogSender {
        private volatile EventLogSender delegate;

        private EventLogSender resolve() {
            EventLogSender current = delegate;
            if (current != null) {
                return current;
            }
            synchronized (this) {
                if (delegate != null) {
                    return delegate;
                }
                try {
                    Class.forName("github.scarsz.discordsrv.DiscordSRV");
                    Class<?> cls =
                            Class.forName("dev.fugu.discord.hub.eventlog.JdaEventLogSender");
                    delegate = (EventLogSender) cls.getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException | LinkageError ex) {
                    return null;
                }
                return delegate;
            }
        }

        @Override
        public ChannelState checkChannel(String channelId) {
            EventLogSender d = resolve();
            return d == null ? ChannelState.UNAVAILABLE : d.checkChannel(channelId);
        }

        @Override
        public boolean sendAsync(
                String channelId,
                EventLogMessage message,
                Runnable onSuccess,
                Consumer<String> onFailure) {
            EventLogSender d = resolve();
            if (d == null) {
                if (onFailure != null) {
                    onFailure.accept(ChannelState.UNAVAILABLE.name());
                }
                return false;
            }
            return d.sendAsync(channelId, message, onSuccess, onFailure);
        }

        @Override
        public boolean sendBlocking(String channelId, EventLogMessage message, long timeoutMs) {
            EventLogSender d = resolve();
            return d != null && d.sendBlocking(channelId, message, timeoutMs);
        }

        @Override
        public Optional<String> resolveAvatarUrl(String playerName, UUID playerUuid) {
            EventLogSender d = resolve();
            return d == null ? Optional.empty() : d.resolveAvatarUrl(playerName, playerUuid);
        }

        @Override
        public List<String> detectDuplicateDiscordSrvSettings(EventLogConfig config) {
            EventLogSender d = resolve();
            return d == null ? List.of() : d.detectDuplicateDiscordSrvSettings(config);
        }
    }

    private static final class DelegatingLinkSource implements DiscordLinkSource {
        private final AtomicReference<DiscordLinkSource> ref;

        private DelegatingLinkSource(AtomicReference<DiscordLinkSource> ref) {
            this.ref = ref;
        }

        @Override
        public java.util.Optional<String> discordId(UUID minecraftUuid) {
            DiscordLinkSource src = ref.get();
            return src == null
                    ? java.util.Optional.empty()
                    : src.discordId(minecraftUuid);
        }
    }
}
