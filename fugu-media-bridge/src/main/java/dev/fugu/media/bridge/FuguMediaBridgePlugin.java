package dev.fugu.media.bridge;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class FuguMediaBridgePlugin extends JavaPlugin {
    private static final int MAX_DISCORD_ATTACH_ATTEMPTS = 60;

    private volatile GatewayClient client;
    private AssetRegistry assets;
    private ImageOfferBook offers;
    private SelfPostTracker selfPosts;
    private RateGate inboundGate;
    private RateGate showGate;
    private RateGate discordGate;
    private RateGate completeGate;
    private RateGate voiceGate;
    private RateGate voiceInboundGate;
    private VoiceInbound voiceInbound;
    private BukkitTask discordAttachTask;
    private int discordAttachAttempts;
    private String mediaConfigUrl = "";

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            client = new GatewayClient(this);
        } catch (IllegalStateException ex) {
            getLogger().severe("FuguMediaBridge disabled: " + ex.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        assets = new AssetRegistry();
        offers = new ImageOfferBook();
        selfPosts = new SelfPostTracker();
        inboundGate = new RateGate(3, 10_000);
        showGate = new RateGate(3, 10_000);
        discordGate = new RateGate(8, 10_000);
        completeGate = new RateGate(5, 10_000);
        voiceGate = new RateGate(1, voiceCooldownSeconds() * 1000L);
        voiceInboundGate = new RateGate(1, voiceInboundCooldownSeconds() * 1000L);
        voiceInbound =
                new VoiceInbound(
                        voiceInboundGate,
                        client::importDiscordAsync,
                        component -> Bukkit.broadcast(component, "fugu.media.use"),
                        task -> {
                            if (isEnabled()) {
                                try {
                                    Bukkit.getScheduler().runTask(this, task);
                                } catch (RuntimeException ignored) {
                                    // plugin disabled concurrently
                                }
                            }
                        },
                        message -> getLogger().warning(message),
                        this::voiceEnabled,
                        this::voiceMaxSeconds);
        PublicGatewayUrlValidator.startupWarning(
                        getConfig().getString("public-gateway-url", ""), client.baseUrl())
                .ifPresent(msg -> getLogger().warning(msg));
        mediaConfigUrl = GatewayOrigin.accept(client.baseUrl()).orElse("");
        if (mediaConfigUrl.isEmpty()) {
            getLogger()
                    .warning(
                            "media config hint disabled: gateway-base-url is not a plain http(s) origin");
        }
        DiscordImageOffers.attach(this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, MediaOfferFrame.CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, VoiceOfferFrame.CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, MediaConfigFrame.CHANNEL);
        getServer().getPluginManager().registerEvents(new MediaConfigListener(this), this);
        if (!mediaConfigUrl.isEmpty()) {
            for (Player player : getServer().getOnlinePlayers()) {
                Bukkit.getScheduler().runTaskLater(this, () -> sendMediaConfig(player), 1L);
            }
            // The upload grant is short-lived. Refresh it while the player stays online.
            Bukkit.getScheduler()
                    .runTaskTimer(
                            this,
                            () -> {
                                if (!mediaConfigUrl.isEmpty()) {
                                    for (Player player : getServer().getOnlinePlayers()) {
                                        sendMediaConfig(player, false);
                                    }
                                }
                            },
                            20L * 120L,
                            20L * 120L);
        }
        if (getCommand("media") != null) {
            getCommand("media").setExecutor(new MediaCommand(this, client, assets));
        }
        if (getConfig().getBoolean("discord-listen", true)) {
            tryAttachDiscord();
            if (!isDiscordSubscribed()) {
                startDiscordAttachRetry();
            }
        }
        getLogger()
                .info(
                        "FuguMediaBridge enabled (B-074 click-to-load) gateway="
                                + client.baseUrl()
                                + " channel="
                                + MediaOfferFrame.CHANNEL
                                + " voice-channel="
                                + VoiceOfferFrame.CHANNEL
                                + " config-channel="
                                + MediaConfigFrame.CHANNEL);
    }

    @Override
    public void onDisable() {
        cancelDiscordAttachTask();
        DiscordImageOffers.detach();
        try {
            DiscordSrvImageHooks.unsubscribe();
        } catch (Throwable ignored) {
            // DiscordSRV class is absent when the plugin was never installed
        }
        if (client != null) {
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, MediaOfferFrame.CHANNEL);
        }
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, VoiceOfferFrame.CHANNEL);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, MediaConfigFrame.CHANNEL);
    }

    /** Send the validated public origin to one Companion after play phase starts. */
    public void sendMediaConfig(Player player) {
        sendMediaConfig(player, true);
    }

    private void sendMediaConfig(Player player, boolean log) {
        if (!isEnabled() || mediaConfigUrl.isEmpty() || player == null || !player.isOnline()) {
            return;
        }
        try {
            String grant = client.issueGrant(player.getUniqueId().toString());
            player.sendPluginMessage(
                    this,
                    MediaConfigFrame.CHANNEL,
                    MediaConfigFrame.encode(new MediaConfigFrame.Config(mediaConfigUrl, grant)));
            if (log) {
                getLogger()
                        .info(
                                "media config sent player="
                                        + player.getUniqueId()
                                        + " gateway="
                                        + mediaConfigUrl);
            }
        } catch (RuntimeException ex) {
            getLogger()
                    .warning(
                            "media config send failed: "
                                    + ex.getClass().getSimpleName());
        }
    }

    private void startDiscordAttachRetry() {
        cancelDiscordAttachTask();
        discordAttachAttempts = 0;
        discordAttachTask =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                this,
                                () -> {
                                    if (!isEnabled()
                                            || !getConfig().getBoolean("discord-listen", true)) {
                                        cancelDiscordAttachTask();
                                        return;
                                    }
                                    if (isDiscordSubscribed()) {
                                        cancelDiscordAttachTask();
                                        return;
                                    }
                                    discordAttachAttempts++;
                                    tryAttachDiscord();
                                    if (isDiscordSubscribed()
                                            || discordAttachAttempts
                                                    >= MAX_DISCORD_ATTACH_ATTEMPTS) {
                                        cancelDiscordAttachTask();
                                    }
                                },
                                100L,
                                100L);
    }

    private void cancelDiscordAttachTask() {
        BukkitTask task = discordAttachTask;
        discordAttachTask = null;
        if (task != null) {
            try {
                task.cancel();
            } catch (RuntimeException ignored) {
                // task already cancelled
            }
        }
    }

    private boolean isDiscordSubscribed() {
        try {
            return DiscordSrvImageHooks.isSubscribed();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void tryAttachDiscord() {
        if (!isEnabled() || !getConfig().getBoolean("discord-listen", true)) {
            return;
        }
        try {
            DiscordSrvImageHooks.subscribe(this);
        } catch (Throwable ex) {
            getLogger().warning("Discord image listen skipped: " + ex.getClass().getSimpleName());
        }
    }

    /**
     * Syncs the allowed guild emoji IDs to MediaGateway asynchronously.
     * Non-fatal when disabled or when MediaGateway is unreachable.
     */
    public CompletableFuture<Boolean> syncEmojiCatalog(
            String version, Map<String, Boolean> idToAnimated) {
        GatewayClient gateway = this.client;
        if (!isEnabled() || gateway == null) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            return gateway.syncEmojiCatalogAsync(version, idToAnimated);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(false);
        }
    }

    /**
     * Remember a Discord CDN URL and tell everyone to click if this is a new offer.
     * Does not download.
     */
    public String announce(String author, String url, int sizeHint) {
        if (sizeHint > DiscordAttachmentFilter.MAX_BYTES) {
            return "TOO_BIG";
        }
        var rejected = DiscordCdnUrls.reject(url);
        if (rejected.isPresent()) {
            return rejected.get();
        }
        long ttlMs = Math.max(1L, getConfig().getLong("offer-ttl-seconds", 600L)) * 1000L;
        ImageOfferBook.Put put =
                offers.put(ImageChat.author(author), url, System.currentTimeMillis(), ttlMs);
        if (put.duplicate()) {
            return "DUP";
        }
        Bukkit.broadcast(ImageChat.component(put.entry().author(), put.entry().id()), "fugu.media.use");
        return "OK";
    }

    public GatewayClient client() {
        return client;
    }

    public AssetRegistry assets() {
        return assets;
    }

    public ImageOfferBook offers() {
        return offers;
    }

    public SelfPostTracker selfPosts() {
        return selfPosts;
    }

    public RateGate inboundGate() {
        return inboundGate;
    }

    public RateGate showGate() {
        return showGate;
    }

    public RateGate discordGate() {
        return discordGate;
    }

    public RateGate completeGate() {
        return completeGate;
    }

    public RateGate voiceGate() {
        return voiceGate;
    }

    public RateGate voiceInboundGate() {
        return voiceInboundGate;
    }

    public VoiceInbound voiceInbound() {
        return voiceInbound;
    }

    public boolean voiceEnabled() {
        try {
            return getConfig().getBoolean("voice-enabled", true);
        } catch (RuntimeException ex) {
            return true;
        }
    }

    public int voiceCooldownSeconds() {
        return normalizeSeconds(configLong("voice-cooldown-seconds", 10L), 10);
    }

    public int voiceInboundCooldownSeconds() {
        return normalizeSeconds(configLong("voice-inbound-cooldown-seconds", 10L), 10);
    }

    public int voiceMaxSeconds() {
        return normalizeVoiceMaxSeconds(configLong("voice-max-seconds", 30L));
    }

    /**
     * {@code voice-max-seconds} normalization (B-261): default 30, clamped to 1..30 so the
     * configured value can never exceed the fixed client (30s) / gateway (30.5s) limits.
     */
    static int normalizeVoiceMaxSeconds(long raw) {
        return VoiceChat.normalizeMaxSeconds(raw);
    }

    private long configLong(String key, long defaultValue) {
        try {
            return getConfig().getLong(key, defaultValue);
        } catch (RuntimeException ex) {
            return defaultValue;
        }
    }

    /** Non-positive or absurd values fall back to the safe default. */
    static int normalizeSeconds(long raw, int defaultValue) {
        if (raw <= 0 || raw > 86_400L) {
            return defaultValue;
        }
        return (int) raw;
    }
}
