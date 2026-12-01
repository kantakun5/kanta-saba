package dev.fugu.combat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Durable offline/fallback box for Combat skill item rewards when Core mailbox is unavailable
 * (BUG-032). Auto-delivered on join with idempotent delivery keys.
 *
 * <p>Delivery is crash-atomic per item (P-016): each YAML row carries its own delivery token, the
 * token is written to the player's PersistentDataContainer and {@code player.saveData()} is forced
 * before the row is removed. A crash before the add keeps the row; a crash after the add but before
 * the row removal leaves a token that makes the retry skip the inventory add and only clean up the
 * row. The clear-before-add pattern that could drop rewards is gone.
 */
final class PendingSkillBox {
    private static final String ENTRY_PREFIX = "@2@";
    private static final int LEGACY_TOKEN_CHARS = 32;

    /** Per-player durable record of delivered tokens (Player PDC in production). */
    interface DeliveryMarks {
        Set<String> delivered(Player player);

        void remember(Player player, String token);

        void forget(Player player, String token);
    }

    /** Production marks: a bounded token list in the player PDC, flushed by saveData(). */
    static final class PlayerDeliveryMarks implements DeliveryMarks {
        static final NamespacedKey KEY =
                NamespacedKey.fromString("fugucombat:skill_reward_deliveries");
        static final int MAX_ENTRIES = 64;

        @Override
        public Set<String> delivered(Player player) {
            PersistentDataContainer pdc = player.getPersistentDataContainer();
            String raw = pdc.get(KEY, PersistentDataType.STRING);
            return parse(raw);
        }

        @Override
        public void remember(Player player, String token) {
            if (token == null || token.isBlank()) {
                return;
            }
            Set<String> ids = delivered(player);
            ids.remove(token);
            ids.add(token);
            List<String> list = new ArrayList<>(ids);
            if (list.size() > MAX_ENTRIES) {
                list = list.subList(list.size() - MAX_ENTRIES, list.size());
            }
            player.getPersistentDataContainer()
                    .set(KEY, PersistentDataType.STRING, String.join("\n", list));
        }

        @Override
        public void forget(Player player, String token) {
            if (token == null || token.isBlank()) {
                return;
            }
            Set<String> ids = delivered(player);
            if (!ids.remove(token)) {
                return;
            }
            PersistentDataContainer pdc = player.getPersistentDataContainer();
            if (ids.isEmpty()) {
                pdc.remove(KEY);
            } else {
                pdc.set(KEY, PersistentDataType.STRING, String.join("\n", ids));
            }
        }

        static Set<String> parse(String raw) {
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

    private record Entry(String token, String encoded) {}

    private final File file;
    private final YamlConfiguration yaml;
    private final Logger logger;
    private final Function<ItemStack, String> encoder;
    private final Function<String, ItemStack> decoder;
    private final DeliveryMarks marks;

    PendingSkillBox(File dataFolder, Logger logger) {
        this(
                dataFolder,
                logger,
                stack -> Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()),
                raw -> ItemStack.deserializeBytes(Base64.getDecoder().decode(raw)),
                new PlayerDeliveryMarks());
    }

    PendingSkillBox(
            File dataFolder,
            Logger logger,
            Function<ItemStack, String> encoder,
            Function<String, ItemStack> decoder) {
        this(dataFolder, logger, encoder, decoder, new PlayerDeliveryMarks());
    }

    PendingSkillBox(
            File dataFolder,
            Logger logger,
            Function<ItemStack, String> encoder,
            Function<String, ItemStack> decoder,
            DeliveryMarks marks) {
        this.file = new File(dataFolder, "pending-skill-rewards.yml");
        this.logger = logger;
        this.encoder = encoder;
        this.decoder = decoder;
        this.marks = marks;
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    synchronized boolean enqueueOnce(String idempotencyKey, UUID playerId, ItemStack stack) {
        if (playerId == null || stack == null || stack.getAmount() <= 0) {
            return false;
        }
        String tokenKey = idempotencyKey == null ? null : sanitizeKey(idempotencyKey);
        if (tokenKey != null && yaml.getBoolean("tokens." + tokenKey, false)) {
            return true;
        }
        try {
            List<String> list = encoded(playerId);
            String entry = newEntry(encoder.apply(stack));
            list.add(entry);
            yaml.set(playerId + ".items", list);
            if (tokenKey != null) {
                yaml.set("tokens." + tokenKey, true);
            }
            if (save()) {
                return true;
            }
            // Do not report success (and do not leave a phantom row) when the atomic write failed.
            list.remove(list.size() - 1);
            yaml.set(playerId + ".items", list.isEmpty() ? null : list);
            if (tokenKey != null) {
                yaml.set("tokens." + tokenKey, null);
            }
            return false;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pending-skill-rewards encode failed player=" + playerId, ex);
            return false;
        }
    }

    synchronized int size(UUID playerId) {
        return playerId == null ? 0 : encoded(playerId).size();
    }

    synchronized int deliver(Player player) {
        if (player == null || !player.isOnline()) {
            return 0;
        }
        UUID id = player.getUniqueId();
        List<String> rows = encoded(id);
        if (rows.isEmpty()) {
            return 0;
        }
        Set<String> alreadyDelivered;
        try {
            alreadyDelivered = new LinkedHashSet<>(marks.delivered(player));
        } catch (RuntimeException ex) {
            // Without a durable player-side record we cannot deliver crash-atomically.
            logger.log(
                    Level.WARNING,
                    "pending-skill-rewards delivery marks unavailable player=" + id,
                    ex);
            return 0;
        }
        int delivered = 0;
        for (String row : rows) {
            Entry entry = parseEntry(row);
            if (entry == null) {
                continue;
            }
            if (alreadyDelivered.contains(entry.token())) {
                // The add already happened in a previous attempt; only the YAML row is stale.
                removeRow(id, entry.token());
                continue;
            }
            ItemStack stack;
            try {
                stack = decoder.apply(entry.encoded());
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "pending-skill-rewards decode failed player=" + id, ex);
                continue;
            }
            if (stack == null || stack.getAmount() <= 0) {
                removeRow(id, entry.token());
                continue;
            }
            var leftover = player.getInventory().addItem(stack);
            if (!leftover.isEmpty()) {
                ItemStack remain = leftover.values().iterator().next();
                if (remain.getAmount() < stack.getAmount()) {
                    // Partial add: shrink the durable row so a retry cannot duplicate the moved part.
                    if (!replaceRow(id, entry.token(), encoder.apply(remain))) {
                        logger.warning(
                                "pending-skill-rewards partial save failed player=" + id + " token="
                                        + entry.token());
                        break;
                    }
                }
                continue;
            }
            try {
                marks.remember(player, entry.token());
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "pending-skill-rewards mark failed player=" + id, ex);
                player.getInventory().removeItem(stack);
                break;
            }
            if (!saveData(player)) {
                // Nothing durable says the item left the box: put it back instead of duplicating.
                player.getInventory().removeItem(stack);
                forgetQuietly(player, entry.token(), id);
                logger.warning("pending-skill-rewards saveData failed player=" + id + " token="
                        + entry.token());
                break;
            }
            alreadyDelivered.add(entry.token());
            delivered++;
            if (!removeRow(id, entry.token())) {
                // The PDC token makes the next attempt skip the add and only clean the row.
                logger.warning("pending-skill-rewards row removal failed player=" + id + " token="
                        + entry.token());
                break;
            }
        }
        if (delivered > 0) {
            player.sendMessage("§d未受取のコンバットスキル報酬を " + delivered + " 個受け取りました");
        }
        return delivered;
    }

    private static String newEntry(String encoded) {
        return ENTRY_PREFIX + UUID.randomUUID() + "@" + encoded;
    }

    private static Entry parseEntry(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (raw.startsWith(ENTRY_PREFIX)) {
            int separator = raw.indexOf('@', ENTRY_PREFIX.length());
            if (separator <= ENTRY_PREFIX.length() || separator >= raw.length() - 1) {
                return null;
            }
            String token = raw.substring(ENTRY_PREFIX.length(), separator);
            String payload = raw.substring(separator + 1);
            return new Entry(token, payload);
        }
        // Legacy row from before per-item tokens: derive a stable token from its payload.
        return new Entry("legacy-" + digest(raw), raw);
    }

    private static String digest(String raw) {
        try {
            byte[] hash =
                    MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            String text = hex.toString();
            return text.length() > LEGACY_TOKEN_CHARS
                    ? text.substring(0, LEGACY_TOKEN_CHARS)
                    : text;
        } catch (NoSuchAlgorithmException ex) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    private boolean saveData(Player player) {
        try {
            player.saveData();
            return true;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pending-skill-rewards player.saveData failed", ex);
            return false;
        }
    }

    private void forgetQuietly(Player player, String token, UUID playerId) {
        try {
            marks.forget(player, token);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "pending-skill-rewards mark rollback failed player=" + playerId, ex);
        }
    }

    private boolean removeRow(UUID playerId, String token) {
        List<String> rows = encoded(playerId);
        List<String> keep = new ArrayList<>(rows.size());
        boolean removed = false;
        for (String row : rows) {
            Entry entry = parseEntry(row);
            if (!removed && entry != null && token.equals(entry.token())) {
                removed = true;
                continue;
            }
            keep.add(row);
        }
        if (!removed) {
            return true;
        }
        yaml.set(playerId + ".items", keep.isEmpty() ? null : keep);
        return save();
    }

    private boolean replaceRow(UUID playerId, String token, String encoded) {
        List<String> rows = encoded(playerId);
        boolean replaced = false;
        List<String> next = new ArrayList<>(rows.size());
        for (String row : rows) {
            Entry entry = parseEntry(row);
            if (!replaced && entry != null && token.equals(entry.token())) {
                next.add(ENTRY_PREFIX + token + "@" + encoded);
                replaced = true;
                continue;
            }
            next.add(row);
        }
        if (!replaced) {
            return false;
        }
        yaml.set(playerId + ".items", next);
        return save();
    }

    private static String sanitizeKey(String raw) {
        return raw.replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    private List<String> encoded(UUID playerId) {
        List<String> out = new ArrayList<>();
        List<?> raw = yaml.getList(playerId + ".items");
        if (raw == null) {
            return out;
        }
        for (Object o : raw) {
            if (o instanceof String s && !s.isBlank()) {
                out.add(s);
            }
        }
        return out;
    }

    private boolean save() {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(parent, file.getName() + ".tmp");
            yaml.save(tmp);
            try {
                Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "pending-skill-rewards.yml save failed", ex);
            return false;
        }
    }
}
