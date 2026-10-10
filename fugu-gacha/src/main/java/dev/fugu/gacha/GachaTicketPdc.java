package dev.fugu.gacha;

import java.util.Locale;
import java.util.Optional;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * Reads gacha ticket PDC written by FuguCore {@code GachaTicketItems}.
 * Keys must stay in sync: {@code fugu:gacha_ticket_rarity}.
 */
public final class GachaTicketPdc {
    public static final NamespacedKey RARITY_KEY = GachaTicketItems.RARITY_KEY;

    private GachaTicketPdc() {}

    public static Optional<String> readRarityName(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta() || RARITY_KEY == null) {
            return Optional.empty();
        }
        String raw =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(RARITY_KEY, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(raw.trim().toUpperCase(Locale.ROOT));
    }
}
