package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Per-item delivery token ledger stored in {@link Player#getPersistentDataContainer()} so
 * {@code player.saveData()} atomically persists both delivered items and their tokens.
 */
final class GachaDeliveryMarker {
    static final int MAX_ENTRIES = 256;
    static final NamespacedKey DELIVERED_TOKENS_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_gacha:delivered_tokens"));

    enum DeliveryOutcome {
        ALREADY_DELIVERED_CLEANED,
        DELIVERED,
        NO_FIT,
        SAVE_DATA_FAILED,
        YAML_CLEANUP_FAILED
    }

    private GachaDeliveryMarker() {}

    static boolean hasToken(Player player, String token) {
        if (player == null || token == null || token.isBlank()) {
            return false;
        }
        String raw = player.getPersistentDataContainer().get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
        return containsToken(raw, token);
    }

    static String recordAndReturnPrev(Player player, String token) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(token, "token");
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        String prev = pdc.get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
        pdc.set(DELIVERED_TOKENS_KEY, PersistentDataType.STRING, addToken(prev, token));
        return prev;
    }

    static void restore(Player player, String prevRaw) {
        if (player == null) {
            return;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (prevRaw == null || prevRaw.isBlank()) {
            pdc.remove(DELIVERED_TOKENS_KEY);
        } else {
            pdc.set(DELIVERED_TOKENS_KEY, PersistentDataType.STRING, prevRaw);
        }
    }

    static boolean saveData(Player player, Logger logger) {
        if (player == null) {
            return false;
        }
        try {
            player.saveData();
            return true;
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "player.saveData failed for " + player.getUniqueId(), ex);
            }
            return false;
        }
    }

    /**
     * Crash-atomic delivery sequence:
     * 1. If token already in PDC (previously flushed by saveData), verify saveData and clean YAML without re-adding.
     * 2. Otherwise check inventory fit, addItem, record token in PDC, flush player.saveData().
     * 3. If saveData fails, roll back PDC and added inventory items and keep YAML untouched.
     * 4. Only after saveData succeeds, remove the entry from YAML.
     */
    static DeliveryOutcome deliverOnceCrashAtomic(
            Player player,
            String token,
            ItemStack stack,
            BooleanSupplier removeYamlAction,
            Logger logger) {
        if (player == null || token == null || token.isBlank() || stack == null || stack.getType().isAir()) {
            return DeliveryOutcome.NO_FIT;
        }
        if (hasToken(player, token)) {
            if (!saveData(player, logger)) {
                return DeliveryOutcome.SAVE_DATA_FAILED;
            }
            return removeYamlAction.getAsBoolean()
                    ? DeliveryOutcome.ALREADY_DELIVERED_CLEANED
                    : DeliveryOutcome.YAML_CLEANUP_FAILED;
        }
        if (!InventoryFit.canFit(player.getInventory(), stack)) {
            return DeliveryOutcome.NO_FIT;
        }
        var leftover = player.getInventory().addItem(stack.clone());
        if (!leftover.isEmpty()) {
            int leftoverCount = leftover.values().stream().mapToInt(ItemStack::getAmount).sum();
            int addedCount = Math.max(0, stack.getAmount() - leftoverCount);
            if (addedCount > 0) {
                ItemStack rollback = stack.clone();
                rollback.setAmount(addedCount);
                player.getInventory().removeItem(rollback);
            }
            return DeliveryOutcome.NO_FIT;
        }
        String prevRaw = recordAndReturnPrev(player, token);
        if (!saveData(player, logger)) {
            restore(player, prevRaw);
            player.getInventory().removeItem(stack.clone());
            return DeliveryOutcome.SAVE_DATA_FAILED;
        }
        return removeYamlAction.getAsBoolean()
                ? DeliveryOutcome.DELIVERED
                : DeliveryOutcome.YAML_CLEANUP_FAILED;
    }

    static boolean containsToken(String raw, String token) {
        if (raw == null || raw.isBlank() || token == null || token.isBlank()) {
            return false;
        }
        for (String line : raw.split("\n")) {
            if (token.equals(line.trim())) {
                return true;
            }
        }
        return false;
    }

    static String addToken(String raw, String token) {
        return addToken(raw, token, MAX_ENTRIES);
    }

    static String addToken(String raw, String token, int maxEntries) {
        Set<String> tokens = parse(raw);
        tokens.remove(token);
        tokens.add(token);
        List<String> list = new ArrayList<>(tokens);
        if (list.size() > maxEntries) {
            list = list.subList(list.size() - maxEntries, list.size());
        }
        return String.join("\n", list);
    }

    static List<String> parseList(String raw) {
        return new ArrayList<>(parse(raw));
    }

    private static Set<String> parse(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }
}
