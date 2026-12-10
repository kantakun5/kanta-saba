package dev.fugu.api.pack;

import java.util.UUID;

/** SPI for the unified static resource pack host (pure Java, Bukkit-independent). */
public interface UnifiedResourcePackService {
    boolean isActive();

    boolean sendToPlayer(UUID playerId);

    String downloadUrl();

    String sha1Hex();

    int boundPort();
}