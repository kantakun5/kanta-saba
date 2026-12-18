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
    public static final NamespacedKey IDENTITY_KEY = GachaTicketItems.IDENTITY_KEY;

    private GachaTicketPdc() {}

    public static Optional<String> readRarityName(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta() || RARITY_KEY == null) {
            return Optional.empty();
        }
        try {
            String raw =
                    stack.getItemMeta()
                            .getPersistentDataContainer()
                            .get(RARITY_KEY, PersistentDataType.STRING);
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(raw.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException ex) {
            // Wrong-type (e.g. INTEGER) PDC must surface as malformed, never as a rarity.
            return Optional.empty();
        }
    }

    /**
     * Type-independent key scan: true when any ticket PDC key is present, regardless of its stored
     * type. This is the corruption-safe candidate test used by consumption protection.
     */
    /** Name-based air check (avoids registry-backed {@code Material#isAir()} in unit contexts). */
    static boolean isAirType(org.bukkit.Material type) {
        if (type == null) {
            return true;
        }
        String name = type.name();
        return "AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name);
    }

    public static boolean isTicketCandidate(ItemStack stack) {
        if (stack == null || isAirType(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        try {
            var keys = stack.getItemMeta().getPersistentDataContainer().getKeys();
            if (keys.contains(RARITY_KEY) || keys.contains(IDENTITY_KEY)) {
                return true;
            }
            // Any ticket-like key in the fugu/fugugacha namespaces counts as a candidate
            // (type-corrupted values included): consumption protection must fail closed.
            for (NamespacedKey key : keys) {
                String ns = key.getNamespace();
                if (("fugu".equals(ns) || "fugugacha".equals(ns))
                        && key.getKey().contains("gacha_ticket")) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException ex) {
            return true; // unreadable PDC on a physical stack: protect it (fail closed)
        }
    }

    /** True when a ticket key exists but does not hold a readable STRING rarity. */
    public static boolean isMalformedTicket(ItemStack stack) {
        return isTicketCandidate(stack) && readRarityName(stack).isEmpty();
    }
}
