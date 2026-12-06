package dev.fugu.discord.hub;

import dev.fugu.discord.hub.catchup.CatchUpStub;
import dev.fugu.discord.hub.chat.BidirectionalChatBridge;
import dev.fugu.discord.hub.chat.ChatSoundService;
import dev.fugu.discord.hub.chat.DiscordSrvChatHook;
import dev.fugu.discord.hub.chat.DiscordSrvEmojiBridge;
import dev.fugu.discord.hub.chat.DiscordUsernameResolver;
import dev.fugu.discord.hub.chat.EmojiCatalog;
import dev.fugu.discord.hub.chat.EmojiText;
import dev.fugu.discord.hub.chat.JdaEmojiCatalogLoader;
import dev.fugu.discord.hub.chat.LinkedChatFormatter;
import dev.fugu.discord.hub.chat.MinecraftChatListener;
import dev.fugu.discord.hub.chat.PublicChat;
import dev.fugu.discord.hub.chat.PublicChatSink;
import dev.fugu.discord.hub.identity.IdentityAdoptJoinListener;
import dev.fugu.discord.hub.identity.IdentityCommand;
import dev.fugu.discord.hub.identity.LinkIdentityAdopter;
import dev.fugu.discord.hub.link.AllowlistDiscordLinkSource;
import dev.fugu.discord.hub.link.DiscordLinkGate;
import dev.fugu.discord.hub.link.DiscordLinkSource;
import dev.fugu.discord.hub.link.DiscordSrvLinkSource;
import dev.fugu.discord.hub.link.LinkEnforcementPolicy;
import dev.fugu.discord.hub.link.LinkGraceKickListener;
import dev.fugu.discord.hub.link.LinkMessages;
import dev.fugu.discord.hub.link.RequiredLinkJoinListener;
import dev.fugu.discord.hub.presence.DiscordSrvPresenceLookup;
import dev.fugu.discord.hub.presence.FuguDiscordExpansion;
import dev.fugu.discord.hub.presence.PresenceBridge;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.summary.LifeKind;
import dev.fugu.api.summary.PlayerLifeLog;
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
import java.time.Duration;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * S4 Hub: required Discord link, identity adopt, presence cache, catch-up stub.
 *
 * <p>DiscordSRV owns bidirectional chat delivery.
 */
public final class FuguDiscordHubPlugin extends JavaPlugin {
    private BidirectionalChatBridge chatBridge;
    private ChatSoundService chatSound;
    private DiscordUsernameResolver usernameResolver;
    private final AtomicReference<DiscordLinkSource> linkSource = new AtomicReference<>();
    private DiscordLinkGate linkGate;
    private IdentityRegistry identityRegistry;
    private LinkIdentityAdopter identityAdopter;
    private IdentityAdoptJoinListener identityAdoptListener;
    private IdentityCommand identityCommand;
    private PresenceBridge presenceBridge;
    private DiscordSrvPresenceLookup presenceLookup;
    private CatchUpStub catchUpStub;
    private boolean linkRequired;
    private int graceSeconds;
    private boolean linkFailOpenWhenDiscordOffline;
    private boolean linkEnforcementRegistered;
    private EmojiCatalog emojiCatalog;
    private DiscordSrvEmojiBridge emojiBridge;
    private boolean emojiHooked;
    private boolean emojiGaveUp;
    private int emojiCatalogCount = -1;
    private ChatLog chatLog;
    private LifeLog lifeLog;
    private SummaryLimits summaryLimits;
    private SummaryCoordinator summaryCoordinator;
    private KimiSummaryClient kimiClient;
    private java.nio.file.Path kimiKeyPath;
    private boolean summaryAvailabilityLogged;
    private SummaryVoiceFeed voiceFeed;
    private DiscordHubPanelProvider hubPanelProvider;
    private DiscordOpHubPanelProvider opPanelProvider;
    private boolean voiceHooked;
    private boolean voiceWaitLogged;
    private Set<String> voiceChannelIds = Set.of();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        linkRequired = getConfig().getBoolean("link-required", true);
        graceSeconds = getConfig().getInt("link-grace-seconds", 300);
        linkFailOpenWhenDiscordOffline =
                getConfig().getBoolean("link-fail-open-when-discord-offline", false);
        chatBridge = new BidirectionalChatBridge(getConfig().getInt("chat-recent-limit", 64));
        chatSound =
                new ChatSoundService(
                        getConfig().getLong("chat-sound-debounce-ms", 500L),
                        getDataFolder().toPath().resolve("chatsound-prefs.yml"),
                        getConfig().getBoolean("chat-sound-minecraft-chat", false));
        usernameResolver = new DiscordUsernameResolver(getLogger());
        usernameResolver.setLookup(this::lookupDiscordUsername);
        presenceBridge =
                new PresenceBridge(getConfig().getLong("presence-ttl-seconds", 120L) * 1000L);
        presenceLookup = new DiscordSrvPresenceLookup(getLogger());
        catchUpStub =
                new CatchUpStub(
                        chatBridge,
                        getConfig().getBoolean("catchup-enabled", true),
                        getConfig().getInt("catchup-max-lines", 20));

        try {
            java.nio.file.Path db =
                    getDataFolder().toPath().resolve("identity-registry.sqlite");
            java.nio.file.Files.createDirectories(getDataFolder().toPath());
            identityRegistry = new IdentityRegistry(db);
            identityAdopter = new LinkIdentityAdopter(identityRegistry, getLogger());
            identityCommand = new IdentityCommand(identityRegistry, this::resolvePlayerUuid);
            getLogger().info("Identity registry open revision=" + identityRegistry.revision());
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Identity registry failed to open", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        startChatSummary();
        hubPanelProvider = new DiscordHubPanelProvider(chatSound, summaryCoordinator);
        getServer()
                .getServicesManager()
                .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
        opPanelProvider = new DiscordOpHubPanelProvider(this);
        getServer().getPluginManager().registerEvents(opPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(HubPanelProvider.class, opPanelProvider, this, ServicePriority.Normal);

        AllowlistDiscordLinkSource fallback = buildAllowlist();
        linkSource.set(fallback);
        linkGate = new DiscordLinkGate(linkRequired, new DelegatingLinkSource(linkSource));
        identityAdoptListener =
                new IdentityAdoptJoinListener(
                        getLogger(),
                        new DelegatingLinkSource(linkSource),
                        identityAdopter,
                        getConfig().getBoolean("identity-kick-on-conflict", true));
        getServer().getPluginManager().registerEvents(identityAdoptListener, this);

        getServer()
                .getPluginManager()
                .registerEvents(
                        new MinecraftChatListener(chatBridge, usernameResolver, chatSound, publicChat()),
                        this);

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
                    Bukkit.getScheduler()
                            .runTask(
                                    this,
                                    () -> {
                                        String shown = EmojiText.toMinecraft(event.message());
                                        String sender =
                                                LinkedChatFormatter.safeDiscordSender(
                                                        event.sender());
                                        String line =
                                                LinkedChatFormatter.plainUnlinked(sender, shown);
                                        Bukkit.broadcastMessage(line);
                                        chatSound.notifyOthers(
                                                null, ChatSoundService.Source.DISCORD);
                                        if (PublicChat.keep(shown)) {
                                            publicChat()
                                                    .accept(
                                                            "dc",
                                                            sender,
                                                            shown,
                                                            System.currentTimeMillis());
                                        }
                                    });
                });

        emojiCatalog = new EmojiCatalog();
        emojiBridge =
                new DiscordSrvEmojiBridge(
                        getLogger(), emojiCatalog, chatBridge, publicChat(), voiceChannelIds);
        Bukkit.getScheduler().runTaskTimer(this, this::tryHookVoice, 40L, 40L);
        if (getConfig().getBoolean("emoji-enabled", true)) {
            Bukkit.getScheduler().runTaskTimer(this, this::tryHookEmoji, 40L, 40L);
            Bukkit.getScheduler()
                    .runTaskTimerAsynchronously(this, this::refreshEmojiCatalog, 100L, 20L * 300L);
        } else {
            getLogger().info("emoji hook off");
        }

        Bukkit.getScheduler().runTaskTimer(this, this::tryAttachDiscordSrvLinkSource, 20L, 40L);

        long pollTicks = Math.max(20L, getConfig().getLong("presence-poll-seconds", 30L) * 20L);
        // Must touch online players on the main thread; lookup is cheap reflection.
        Bukkit.getScheduler().runTaskTimer(this, this::pollPresence, pollTicks, pollTicks);

        registerPlaceholderExpansion();

        if (linkRequired) {
            DiscordLinkSource source = linkSource.get();
            boolean attached = source instanceof DiscordSrvLinkSource;
            int allowlistSize =
                    source instanceof AllowlistDiscordLinkSource allow ? allow.size() : 0;
            if (LinkEnforcementPolicy.shouldEnforce(
                    true, attached, allowlistSize, linkFailOpenWhenDiscordOffline)) {
                registerLinkEnforcement();
                if (!attached && allowlistSize == 0) {
                    getLogger()
                            .warning(
                                    "link-required=true FAIL-CLOSED: DiscordSRV not yet attached and allowlist empty; denying unlinked logins until attached. Players see the Japanese service-unavailable notice."
                                            + " link-fail-open-when-discord-offline="
                                            + linkFailOpenWhenDiscordOffline);
                }
            } else {
                getLogger()
                        .warning(
                                "link-required=true but FAIL-OPEN requested while DiscordSRV is offline with an empty allowlist; unlinked logins are allowed until DiscordSRV attaches.");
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
                                + getConfig().getBoolean("catchup-enabled", true));
    }

    private void pollPresence() {
        DiscordLinkSource src = linkSource.get();
        if (src == null || presenceLookup == null || presenceBridge == null) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            src.discordId(player.getUniqueId())
                    .ifPresent(
                            discordId -> {
                                PresenceBridge.DiscordPresence presence =
                                        presenceLookup
                                                .lookup(discordId)
                                                .map(PresenceBridge::normalize)
                                                .orElse(PresenceBridge.DiscordPresence.UNKNOWN);
                                presenceBridge.putObserved(
                                        player.getUniqueId(), discordId, presence);
                            });
        }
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

    private volatile LinkGraceKickListener linkGraceListener;

    private void tryAttachDiscordSrvLinkSource() {
        if (linkSource.get() instanceof DiscordSrvLinkSource) {
            return;
        }
        DiscordSrvLinkSource.tryCreate(getLogger())
                .ifPresent(
                        src -> {
                            linkSource.set(src);
                            getLogger().info("Attached DiscordSRV AccountLinkManager");
                            if (linkRequired) {
                                registerLinkEnforcement();
                                reevaluateOnlinePlayersAfterAttach();
                            }
                        });
    }

    private void reevaluateOnlinePlayersAfterAttach() {
        // BUG-057: Re-evaluate already-online players once DiscordSRV attaches.
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (linkGate.evaluate(player.getUniqueId()) == DiscordLinkGate.Decision.ALLOW) {
                if (identityAdoptListener != null) {
                    identityAdoptListener.adoptFor(player);
                }
                continue;
            }
            LinkGraceKickListener grace = linkGraceListener;
            if (grace != null) {
                grace.enforcePlayer(player);
            } else {
                getLogger().warning("Kicking unlinked player on DiscordSRV attach: " + player.getUniqueId());
                player.kick(
                        net.kyori.adventure.text.Component.text(
                                LinkMessages.KICK_REQUIRED,
                                net.kyori.adventure.text.format.NamedTextColor.RED));
            }
        }
    }

    private void registerLinkEnforcement() {
        if (linkEnforcementRegistered) {
            return;
        }
        linkEnforcementRegistered = true;
        if (graceSeconds > 0) {
            LinkGraceKickListener listener =
                    new LinkGraceKickListener(
                            this,
                            getLogger(),
                            linkGate,
                            graceSeconds,
                            identityAdoptListener,
                            this::discordLinkServiceOffline);
            linkGraceListener = listener;
            getServer().getPluginManager().registerEvents(listener, this);
            getLogger().info("Link enforcement=graceKick seconds=" + graceSeconds);
        } else {
            getServer()
                    .getPluginManager()
                    .registerEvents(
                            new RequiredLinkJoinListener(
                                    getLogger(), linkGate, this::discordLinkServiceOffline),
                            this);
            getLogger().info("Link enforcement=preLoginDeny");
        }
    }

    /**
     * True when there is no working link path: DiscordSRV is not attached and the static allowlist is
     * empty. Used for the dedicated Japanese "service offline" notice.
     */
    private boolean discordLinkServiceOffline() {
        DiscordLinkSource source = linkSource.get();
        if (source instanceof DiscordSrvLinkSource) {
            return false;
        }
        return !(source instanceof AllowlistDiscordLinkSource allow) || allow.size() == 0;
    }

    private Optional<String> lookupDiscordUsername(UUID minecraftUuid) {
        DiscordLinkSource src = linkSource.get();
        if (src == null) {
            return Optional.empty();
        }
        Optional<String> snowflake = src.discordId(minecraftUuid);
        if (snowflake.isEmpty()) {
            return Optional.empty();
        }
        // Prefer config override map mc-uuid=username or snowflake=username. Never expose the
        // numeric snowflake in Minecraft chat.
        String mapped = getConfig().getString("discord-usernames." + minecraftUuid);
        if (mapped != null && !mapped.isBlank() && !LinkedChatFormatter.isSnowflake(mapped)) {
            return Optional.of(mapped.trim());
        }
        mapped = getConfig().getString("discord-usernames." + snowflake.get());
        if (mapped != null && !mapped.isBlank() && !LinkedChatFormatter.isSnowflake(mapped)) {
            return Optional.of(mapped.trim());
        }
        return Optional.empty();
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
        if (hubPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider = null;
        }
        if (opPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, opPanelProvider);
            opPanelProvider.clearState();
            opPanelProvider = null;
        }
        if (emojiBridge != null) {
            emojiBridge.unsubscribe();
            emojiBridge = null;
        }
        if (voiceFeed != null) {
            voiceFeed.unsubscribe();
            voiceFeed = null;
        }
        if (lifeLog != null) {
            getServer().getServicesManager().unregister(PlayerLifeLog.class, lifeLog);
            lifeLog = null;
        }
        if (kimiClient != null) {
            kimiClient.close();
            kimiClient = null;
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
        if (!command.getName().equalsIgnoreCase("fugudiscord")
                && !command.getName().equalsIgnoreCase("chatsound")) {
            return false;
        }
        if (command.getName().equalsIgnoreCase("chatsound")) {
            return handleChatSound(sender, args);
        }
        if (!sender.hasPermission("fugu.discord.admin")) {
            sender.sendMessage(LinkMessages.ADMIN_ONLY);
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("identity")) {
            return handleIdentity(sender, args);
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            var srvPlugin = Bukkit.getPluginManager().getPlugin("DiscordSRV");
            boolean srv = srvPlugin != null && srvPlugin.isEnabled();
            DiscordLinkSource src = linkSource.get();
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
                            + (identityAdopter == null ? "-" : identityAdopter.revision()));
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
                sender.sendMessage(
                        e.minecraftUuid()
                                + " discord="
                                + e.maskedDiscordId()
                                + " "
                                + e.presence());
                n++;
            }
            if (n == 0) {
                sender.sendMessage("presence cache empty (wait for poll or /fugudiscord presence set)");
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
        if (args[0].equalsIgnoreCase("inject") && args.length >= 3) {
            String user = args[1];
            String msg = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
            String shown = EmojiText.toMinecraft(msg);
            chatBridge.publish(
                    BidirectionalChatBridge.Direction.DISCORD_TO_MINECRAFT, user, shown);
            sender.sendMessage("injected Discord→MC from " + user);
            return true;
        }
        if (args[0].equalsIgnoreCase("summary")) {
            return handleSummary(sender, args);
        }
        sender.sendMessage(
                "/fugudiscord <status|adopt|identity|presence [set <online|idle|dnd|offline>]|catchup|inject|inject-event|summary>");
        return true;
    }

    private boolean handleChatSound(
            org.bukkit.command.CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(HubTexts.PLAYERS_ONLY);
            return true;
        }
        if (chatSound == null) {
            sender.sendMessage("チャット着信音は使えません");
            return true;
        }
        UUID id = player.getUniqueId();
        String sub = args.length == 0 ? "toggle" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "on" -> chatSound.setMode(id, chatSound.defaultMode());
            case "off" -> chatSound.setMode(id, ChatSoundService.Mode.OFF);
            case "mc", "minecraft" -> chatSound.setMode(id, ChatSoundService.Mode.MINECRAFT);
            case "discord", "dc" -> chatSound.setMode(id, ChatSoundService.Mode.DISCORD);
            case "status" -> {
                sender.sendMessage(chatSoundStatus(chatSound.mode(id)));
                return true;
            }
            case "toggle" -> chatSound.toggle(id);
            default -> {
                sender.sendMessage("使い方: /chatsound on|off|mc|discord|status");
                return true;
            }
        }
        sender.sendMessage(chatSoundStatus(chatSound.mode(id)));
        return true;
    }

    private static String chatSoundStatus(ChatSoundService.Mode mode) {
        return switch (mode) {
            case OFF -> "チャット着信音: オフ";
            case BOTH -> "チャット着信音: Minecraft と Discord の両方";
            case MINECRAFT -> "チャット着信音: Minecraft のみ";
            case DISCORD -> "チャット着信音: Discord のみ";
        };
    }

    private boolean handleIdentity(
            org.bukkit.command.CommandSender sender, String[] args) {
        if (identityCommand == null) {
            sender.sendMessage("identity は使えません");
            return true;
        }
        String[] rest = java.util.Arrays.copyOfRange(args, 1, args.length);
        IdentityCommand.Outcome outcome = identityCommand.execute(rest, true);
        for (String line : outcome.lines()) {
            sender.sendMessage(line);
        }
        if (outcome.ok()
                && rest.length > 0
                && rest[0].equalsIgnoreCase("resolve")
                && sender instanceof Player player
                && identityAdoptListener != null) {
            LinkIdentityAdopter.Result adopted = identityAdoptListener.adoptFor(player);
            sender.sendMessage(
                    "再連携: "
                            + adopted.outcome()
                            + " personId="
                            + (adopted.personId() == null ? "-" : adopted.personId().value()));
        }
        return true;
    }

    private java.util.Optional<UUID> resolvePlayerUuid(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return java.util.Optional.of(online.getUniqueId());
        }
        var offline = Bukkit.getOfflinePlayerIfCached(name);
        return offline == null ? java.util.Optional.empty() : java.util.Optional.of(offline.getUniqueId());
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
        chatLog = new ChatLog(data.resolve("chat-log.tsv"), logHours, logBytes);
        chatLog.compact(System.currentTimeMillis());
        lifeLog = new LifeLog(data.resolve("life-log.tsv"), logHours, logBytes, enabledLifeKinds());
        getServer()
                .getServicesManager()
                .register(PlayerLifeLog.class, lifeLog, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(new AdvancementLifeListener(lifeLog), this);
        voiceFeed = new SummaryVoiceFeed(getLogger(), voiceChannelIds, publicChat());
        AbsenceTracker absence = new AbsenceTracker(data.resolve("last-quit.tsv"));
        absence.load();
        SummarySent sent = new SummarySent(data.resolve("summary-sent.tsv"));
        sent.load();
        ChatSummaryService service =
                new ChatSummaryService(
                        chatLog,
                        lifeLog,
                        sent,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        summaryLimits,
                        this::summaryModel,
                        System::currentTimeMillis,
                        task -> Bukkit.getScheduler().runTaskAsynchronously(this, task));
        summaryCoordinator = new SummaryCoordinator(this, absence, service, summaryLimits);
        getServer().getPluginManager().registerEvents(summaryCoordinator, this);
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
                getLogger().info("summary vc waiting: DiscordSRV is not loaded. mc and linked Discord stay on.");
            }
            return;
        }
        try {
            voiceHooked = voiceFeed.trySubscribe();
        } catch (Throwable ex) {
            voiceHooked = true;
            Throwable shown = ex.getCause() == null ? ex : ex.getCause();
            getLogger().info("summary vc skipped: " + shown.getClass().getSimpleName() + ". mc and dc stay on.");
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
                refreshEmojiCatalog();
            }
        } catch (Throwable ex) {
            emojiGaveUp = true;
            Throwable shown = ex.getCause() == null ? ex : ex.getCause();
            getLogger().info("emoji hook unavailable " + shown.getClass().getSimpleName());
        }
    }

    private void refreshEmojiCatalog() {
        if (emojiCatalog == null) {
            return;
        }
        JdaEmojiCatalogLoader.tryLoad()
                .ifPresent(
                        map -> {
                            int next = map.size();
                            emojiCatalog.replace(map);
                            if (next != emojiCatalogCount) {
                                emojiCatalogCount = next;
                                getLogger().info("emoji catalog count=" + next);
                            }
                        });
    }

    public BidirectionalChatBridge chatBridge() {
        return chatBridge;
    }

    public DiscordLinkGate linkGate() {
        return linkGate;
    }

    public LinkIdentityAdopter identityAdopter() {
        return identityAdopter;
    }

    public PresenceBridge presenceBridge() {
        return presenceBridge;
    }

    boolean isDiscordSrvActive() {
        var srvPlugin = Bukkit.getPluginManager().getPlugin("DiscordSRV");
        return srvPlugin != null && srvPlugin.isEnabled();
    }

    boolean isLinkRequired() {
        return linkRequired;
    }

    String linkSourceName() {
        DiscordLinkSource src = linkSource.get();
        return src == null ? "-" : src.getClass().getSimpleName();
    }

    long identityRevision() {
        return identityAdopter == null ? 0L : identityAdopter.revision();
    }

    java.util.List<PresenceBridge.Entry> presenceSnapshot() {
        return presenceBridge == null ? java.util.List.of() : java.util.List.copyOf(presenceBridge.snapshot());
    }

    SummaryLimits summaryLimits() {
        return summaryLimits;
    }

    boolean hasSummaryApiKey() {
        return kimiClient != null || (kimiKeyPath != null && KimiKey.read(kimiKeyPath).isPresent());
    }

    int chatLogLineCount() {
        return chatLog == null ? 0 : chatLog.lines(System.currentTimeMillis()).size();
    }

    IdentityCommand.Outcome inspectIdentity(String target) {
        if (identityCommand == null) {
            return new IdentityCommand.Outcome(false, java.util.List.of("identity は使えません"));
        }
        return identityCommand.execute(new String[] {"inspect", target}, true);
    }

    LinkIdentityAdopter.Result adoptPlayer(Player player) {
        if (identityAdoptListener == null || player == null) {
            return null;
        }
        return identityAdoptListener.adoptFor(player);
    }

    java.util.List<String> catchUpLines() {
        return catchUpStub == null ? java.util.List.of("catch-up unavailable") : catchUpStub.render();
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
