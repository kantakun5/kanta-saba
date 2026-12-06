package dev.fugu.media.bridge;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMediaBridgePlugin extends JavaPlugin {
    private GatewayClient client;
    private AssetRegistry assets;
    private ImageOfferBook offers;
    private RateGate inboundGate;
    private RateGate showGate;
    private RateGate discordGate;
    private RateGate completeGate;
    private String mediaConfigUrl = "";
    private MediaHubPanelProvider hubPanelProvider;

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
        inboundGate = new RateGate(3, 10_000);
        showGate = new RateGate(3, 10_000);
        discordGate = new RateGate(8, 10_000);
        completeGate = new RateGate(5, 10_000);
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
        hubPanelProvider = new MediaHubPanelProvider(this, client, assets, offers, mediaConfigUrl);
        getServer().getPluginManager().registerEvents(hubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
        if (getCommand("media") != null) {
            getCommand("media").setExecutor(new MediaCommand(this, client, assets));
        }
        if (getConfig().getBoolean("discord-listen", true)) {
            tryAttachDiscord();
            Bukkit.getScheduler().runTaskLater(this, this::tryAttachDiscord, 100L);
        }
        getLogger()
                .info(
                        "FuguMediaBridge enabled (B-074 click-to-load) gateway="
                                + client.baseUrl()
                                + " channel="
                                + MediaOfferFrame.CHANNEL
                                + " config-channel="
                                + MediaConfigFrame.CHANNEL);
    }

    @Override
    public void onDisable() {
        if (hubPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider.clearState();
            hubPanelProvider = null;
        }
        DiscordImageOffers.detach();
        try {
            DiscordSrvImageHooks.unsubscribe();
        } catch (Throwable ignored) {
            // DiscordSRV class is absent when the plugin was never installed
        }
        if (client != null) {
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, MediaOfferFrame.CHANNEL);
        }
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
}
