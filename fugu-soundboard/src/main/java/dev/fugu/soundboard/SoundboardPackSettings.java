package dev.fugu.soundboard;

import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;

/** Resource-pack hosting for Discord/custom sounds. */
record SoundboardPackSettings(
        boolean enabled,
        int httpPort,
        String publicBaseUrl,
        boolean required,
        String prompt,
        boolean sendOnJoin,
        String gatewayPackPath) {

    static SoundboardPackSettings load(FileConfiguration config, Logger logger) {
        boolean enabled = config.getBoolean("custom-pack.enabled", true);
        int port = config.getInt("custom-pack.http-port", 8167);
        if (port < 1 || port > 65535) {
            logger.warning("custom-pack.http-port must be 1..65535, using 8167");
            port = 8167;
        }
        String base = config.getString("custom-pack.public-base-url", "");
        if (base == null) {
            base = "";
        }
        base = base.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        boolean required = config.getBoolean("custom-pack.required", false);
        String prompt = config.getString("custom-pack.prompt", "Fugu サウンドボード");
        if (prompt == null || prompt.isBlank()) {
            prompt = "Fugu サウンドボード";
        }
        boolean sendOnJoin = config.getBoolean("custom-pack.send-on-join", true);
        String gatewayPackPath = config.getString("custom-pack.gateway-pack-path", "");
        if (gatewayPackPath == null) {
            gatewayPackPath = "";
        }
        return new SoundboardPackSettings(
                enabled,
                port,
                base,
                required,
                prompt,
                sendOnJoin,
                gatewayPackPath.trim());
    }
}
