package dev.fugu.core.api;

import java.util.List;
import java.util.UUID;

/** Read-only query SPI registered in Bukkit ServicesManager by FuguEnchantBridge. */
public interface EnchantBridgeQuery {
    List<String> loadoutLines(UUID playerId);

    double sharpnessBonus(UUID playerId);

    double protectionFlat(UUID playerId);
}
