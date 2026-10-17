package dev.fugu.media.bridge;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMediaBridgePlugin extends JavaPlugin {
    private GatewayClient client;
    private AssetRegistry assets;
    private ImageOfferBook offers;
    private RateGate inboundGate;
    private RateGate showGate;
    private RateGate discordGate;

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
        DiscordImageOffers.attach(this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, MediaOfferFrame.CHANNEL);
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
                                + MediaOfferFrame.CHANNEL);
    }

    @Override
    public void onDisable() {
        DiscordImageOffers.detach();
        try {
            DiscordSrvImageHooks.unsubscribe();
        } catch (Throwable ignored) {
            // DiscordSRV class is absent when the plugin was never installed
        }
        if (client != null) {
            getServer().getMessenger().unregisterOutgoingPluginChannel(this, MediaOfferFrame.CHANNEL);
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
}
