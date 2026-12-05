package dev.fugu.trade;

import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/** Atomic YAML snapshot of unsettled and partial trade sessions for crash/reboot recovery. */
final class TradePersistence {
    private final File file;
    private final YamlConfiguration yaml;
    private final Logger logger;

    TradePersistence(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "sessions.yml");
        this.logger = logger;
        this.yaml = TradeYamlFile.loadOrPreserveCorrupt(file, logger);
    }

    synchronized boolean save(TradeSession session) {
        if (session == null) {
            return false;
        }
        String root = "sessions." + session.id();
        synchronized (session) {
            yaml.set(root + ".left", session.leftId().toString());
            yaml.set(root + ".right", session.rightId().toString());
            yaml.set(root + ".left-name", session.leftName());
            yaml.set(root + ".right-name", session.rightName());
            yaml.set(root + ".left-coins", session.leftCoinsMinor());
            yaml.set(root + ".right-coins", session.rightCoinsMinor());
            yaml.set(root + ".phase", session.phase().name());
            yaml.set(root + ".settle-attempt", session.settleAttempt());
            yaml.set(root + ".settle-epoch", session.settleControlEpoch());
            yaml.set(root + ".settle-left-offered", session.settleLeftOffered());
            yaml.set(root + ".settle-right-offered", session.settleRightOffered());
            yaml.set(root + ".settle-tax-percent", session.settleTaxPercent());
            yaml.set(root + ".left-hold-op", session.leftHoldOp());
            yaml.set(root + ".right-hold-op", session.rightHoldOp());
            yaml.set(root + ".left-tax-hold-op", session.leftTaxHoldOp());
            yaml.set(root + ".right-tax-hold-op", session.rightTaxHoldOp());
            yaml.set(root + ".left-tax-released", session.leftTaxReleased());
            yaml.set(root + ".right-tax-released", session.rightTaxReleased());
            yaml.set(root + ".left-tax-done", session.leftTaxDone());
            yaml.set(root + ".right-tax-done", session.rightTaxDone());
            yaml.set(root + ".left-tax-treasury-paid", session.leftTaxTreasuryPaid());
            yaml.set(root + ".left-tax-burned", session.leftTaxBurned());
            yaml.set(root + ".right-tax-treasury-paid", session.rightTaxTreasuryPaid());
            yaml.set(root + ".right-tax-burned", session.rightTaxBurned());
            yaml.set(root + ".left-tax-fallback", session.taxFallback("left"));
            yaml.set(root + ".right-tax-fallback", session.taxFallback("right"));
            yaml.set(root + ".left-captured", session.leftCaptured());
            yaml.set(root + ".right-captured", session.rightCaptured());
            yaml.set(root + ".capture-phase-started", session.capturePhaseStarted());
            yaml.set(root + ".rollback-pending", session.rollbackPending());
            yaml.set(root + ".cancel-after-rollback", session.cancelAfterRollback());
            yaml.set(root + ".left-treasury-hold-op", session.leftTreasuryHoldOp());
            yaml.set(root + ".right-treasury-hold-op", session.rightTreasuryHoldOp());
            yaml.set(root + ".left-items", encode(session.itemsSnapshot(session.leftId())));
            yaml.set(root + ".right-items", encode(session.itemsSnapshot(session.rightId())));
            yaml.set(root + ".deliver-left", encodeList(session.deliverSnapshot(session.leftId())));
            yaml.set(root + ".deliver-right", encodeList(session.deliverSnapshot(session.rightId())));
        }
        return TradeYamlFile.writeAtomically(file, yaml, logger);
    }

    synchronized boolean remove(UUID sessionId) {
        if (sessionId == null) {
            return false;
        }
        yaml.set("sessions." + sessionId, null);
        return TradeYamlFile.writeAtomically(file, yaml, logger);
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
                long leftCoins = section.getLong(key + ".left-coins");
                long rightCoins = section.getLong(key + ".right-coins");
                session.loadPersisted(
                        leftCoins,
                        rightCoins,
                        decode(section.getStringList(key + ".left-items")),
                        decode(section.getStringList(key + ".right-items")),
                        phase,
                        section.getLong(key + ".settle-attempt", 0L),
                        section.getLong(key + ".settle-epoch", 0L),
                        section.getLong(key + ".settle-left-offered", leftCoins),
                        section.getLong(key + ".settle-right-offered", rightCoins),
                        section.getInt(key + ".settle-tax-percent", TradeLogic.DEFAULT_TAX_PERCENT),
                        section.getString(key + ".left-hold-op"),
                        section.getString(key + ".right-hold-op"),
                        section.getString(key + ".left-tax-hold-op"),
                        section.getString(key + ".right-tax-hold-op"),
                        section.getBoolean(key + ".left-tax-released", false),
                        section.getBoolean(key + ".right-tax-released", false),
                        section.getBoolean(key + ".left-tax-done", false),
                        section.getBoolean(key + ".right-tax-done", false),
                        section.getLong(key + ".left-tax-treasury-paid", 0L),
                        section.getLong(key + ".left-tax-burned", 0L),
                        section.getLong(key + ".right-tax-treasury-paid", 0L),
                        section.getLong(key + ".right-tax-burned", 0L),
                        section.getBoolean(key + ".left-tax-fallback", false),
                        section.getBoolean(key + ".right-tax-fallback", false),
                        section.getBoolean(key + ".left-captured", false),
                        section.getBoolean(key + ".right-captured", false),
                        section.getBoolean(key + ".capture-phase-started", false),
                        section.getBoolean(key + ".rollback-pending", false),
                        section.getBoolean(key + ".cancel-after-rollback", false),
                        section.getString(key + ".left-treasury-hold-op"),
                        section.getString(key + ".right-treasury-hold-op"),
                        decode(section.getStringList(key + ".deliver-left")),
                        decode(section.getStringList(key + ".deliver-right")));
                session.setLoadedFromBoot(true);
                out.add(session);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "skip broken trade session " + key, ex);
            }
        }
        return out;
    }

    synchronized boolean clearAll() {
        yaml.set("sessions", null);
        return TradeYamlFile.writeAtomically(file, yaml, logger);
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
}
