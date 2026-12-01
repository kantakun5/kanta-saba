package dev.fugu.trade;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/** YAML snapshot of unsettled sessions. Restart cancels them (no auto-settle). */
final class TradePersistence {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;

    TradePersistence(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "sessions.yml");
        this.logger = logger;
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    synchronized boolean save(TradeSession session) {
        String root = "sessions." + session.id();
        yaml.set(root + ".left", session.leftId().toString());
        yaml.set(root + ".right", session.rightId().toString());
        yaml.set(root + ".left-name", session.leftName());
        yaml.set(root + ".right-name", session.rightName());
        yaml.set(root + ".left-coins", session.leftCoinsMinor());
        yaml.set(root + ".right-coins", session.rightCoinsMinor());
        yaml.set(root + ".phase", session.phase().name());
        yaml.set(root + ".left-hold-op", session.leftHoldOp());
        yaml.set(root + ".right-hold-op", session.rightHoldOp());
        yaml.set(root + ".commit-started", session.commitStarted());
        yaml.set(root + ".left-tax-done", session.leftTaxDone());
        yaml.set(root + ".right-tax-done", session.rightTaxDone());
        yaml.set(root + ".left-captured", session.leftCaptured());
        yaml.set(root + ".right-captured", session.rightCaptured());
        yaml.set(root + ".left-tax-fallback", session.taxFallback("left"));
        yaml.set(root + ".right-tax-fallback", session.taxFallback("right"));
        yaml.set(root + ".left-items", encode(session.itemsSnapshot(session.leftId())));
        yaml.set(root + ".right-items", encode(session.itemsSnapshot(session.rightId())));
        yaml.set(root + ".deliver-left", encodeList(session.deliverSnapshot(session.leftId())));
        yaml.set(root + ".deliver-right", encodeList(session.deliverSnapshot(session.rightId())));
        return persist();
    }

    synchronized void remove(UUID sessionId) {
        yaml.set("sessions." + sessionId, null);
        persist();
    }

    synchronized List<TradeSession> loadAll() {
        List<TradeSession> out = new ArrayList<>();
        ConfigurationSection section = yaml.getConfigurationSection("sessions");
        if (section == null) {
            return out;
        }
        for (String key : section.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                UUID left = UUID.fromString(section.getString(key + ".left"));
                UUID right = UUID.fromString(section.getString(key + ".right"));
                TradeSession session =
                        new TradeSession(
                                id,
                                left,
                                section.getString(key + ".left-name", "?"),
                                right,
                                section.getString(key + ".right-name", "?"));
                TradeSession.Phase phase = TradeSession.Phase.OFFERING;
                try {
                    phase = TradeSession.Phase.valueOf(section.getString(key + ".phase", "OFFERING"));
                } catch (IllegalArgumentException ignored) {
                    // keep OFFERING
                }
                session.loadPersisted(
                        section.getLong(key + ".left-coins"),
                        section.getLong(key + ".right-coins"),
                        decode(section.getStringList(key + ".left-items")),
                        decode(section.getStringList(key + ".right-items")),
                        phase,
                        section.getString(key + ".left-hold-op"),
                        section.getString(key + ".right-hold-op"),
                        decode(section.getStringList(key + ".deliver-left")),
                        decode(section.getStringList(key + ".deliver-right")),
                        section.getBoolean(key + ".commit-started", false),
                        section.getBoolean(key + ".left-tax-done", false),
                        section.getBoolean(key + ".right-tax-done", false),
                        section.getBoolean(key + ".left-captured", false),
                        section.getBoolean(key + ".right-captured", false),
                        section.getBoolean(key + ".left-tax-fallback", false),
                        section.getBoolean(key + ".right-tax-fallback", false));
                out.add(session);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "skip broken trade session " + key, ex);
            }
        }
        return out;
    }

    synchronized void clearAll() {
        yaml.set("sessions", null);
        persist();
    }

    private List<String> encodeList(List<ItemStack> items) {
        List<String> out = new ArrayList<>();
        if (items == null) {
            return out;
        }
        for (ItemStack stack : items) {
            if (TradeSession.isEmpty(stack)) {
                continue;
            }
            out.add(Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()));
        }
        return out;
    }

    private List<String> encode(ItemStack[] items) {
        List<String> out = new ArrayList<>();
        if (items == null) {
            return out;
        }
        for (ItemStack stack : items) {
            if (TradeSession.isEmpty(stack)) {
                out.add("");
            } else {
                out.add(Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()));
            }
        }
        return out;
    }

    private ItemStack[] decode(List<String> encoded) {
        ItemStack[] out = new ItemStack[TradeLogic.OFFER_SLOTS];
        if (encoded == null) {
            return out;
        }
        int n = Math.min(out.length, encoded.size());
        for (int i = 0; i < n; i++) {
            String raw = encoded.get(i);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                out[i] = ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "item decode failed slot=" + i, ex);
            }
        }
        return out;
    }

    private boolean persist() {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(parent, file.getName() + ".tmp");
            yaml.save(tmp);
            try {
                java.nio.file.Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                java.nio.file.Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "sessions.yml save failed", ex);
            return false;
        }
    }
}
