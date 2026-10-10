package dev.fugu.media.bridge;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMediaBridgePlugin extends JavaPlugin {
    private GatewayClient client;
    private AssetRegistry assets;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        client = new GatewayClient(this);
        assets = new AssetRegistry();
        if (getCommand("media") != null) {
            getCommand("media").setExecutor(new MediaCommand(this, client, assets));
        }
        getLogger()
                .info(
                        "FuguMediaBridge enabled (S9-2 discord post) gateway="
                                + client.baseUrl());
    }

    public GatewayClient client() {
        return client;
    }

    public AssetRegistry assets() {
        return assets;
    }
}
