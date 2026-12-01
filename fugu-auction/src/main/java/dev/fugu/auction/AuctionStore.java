package dev.fugu.auction;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** Unfinished lot only. SQLite is not used. */
final class AuctionStore {
    private final File file;
    private final Logger logger;

    AuctionStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "lot.yml");
        this.logger = logger;
    }

    boolean filePresent() {
        return file.exists();
    }

    synchronized AuctionLot load() {
        if (!file.exists()) {
            return null;
        }
        FileConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        String rawId = yaml.getString("lot.id");
        if (rawId == null || rawId.isBlank()) {
            logger.warning("auction lot.yml has no id");
            return null;
        }
        try {
            AuctionLot lot = new AuctionLot();
            lot.id = UUID.fromString(rawId);
            lot.sellerId = UUID.fromString(yaml.getString("lot.seller-id"));
            lot.sellerName = yaml.getString("lot.seller-name", "");
            lot.itemLabel = yaml.getString("lot.item-label", "");
            lot.minMinor = yaml.getLong("lot.min-minor");
            lot.phase = AuctionLot.Phase.valueOf(yaml.getString("lot.phase", "ANNOUNCE"));
            lot.announceEndsAtMs = yaml.getLong("lot.announce-ends-at");
            lot.bidEndsAtMs = yaml.getLong("lot.bid-ends-at");
            lot.controlEpoch = yaml.getLong("lot.control-epoch");
            lot.nextSeq = Math.max(1, yaml.getInt("lot.next-seq", 1));
            lot.sinkDone = yaml.getBoolean("lot.sink-done");
            lot.captureDone = yaml.getBoolean("lot.capture-done");
            lot.itemDelivered = yaml.getBoolean("lot.item-delivered");
            lot.releasedTaxHoldIds.addAll(yaml.getStringList("lot.released-tax-holds"));
            lot.capturedNetHoldIds.addAll(yaml.getStringList("lot.captured-net-holds"));
            lot.sinkOperationId = yaml.getString("lot.sink-operation-id", "");
            lot.captureOperationId = yaml.getString("lot.capture-operation-id", "");
            lot.taxFallback = yaml.getBoolean("lot.tax-fallback");
            lot.settledTreasuryMinor = yaml.getLong("lot.settled-treasury-minor");
            lot.settledBurnMinor = yaml.getLong("lot.settled-burn-minor");
            lot.settledTreasuryFallback = yaml.getBoolean("lot.settled-treasury-fallback");
            String encoded = yaml.getString("lot.item", "");
            lot.itemBytes = encoded.isBlank() ? new byte[0] : Base64.getDecoder().decode(encoded);
            for (String id : yaml.getStringList("lot.participants")) {
                lot.participants.add(UUID.fromString(id));
            }
            ConfigurationSection accepted = yaml.getConfigurationSection("lot.last-accepted");
            if (accepted != null) {
                for (String key : accepted.getKeys(false)) {
                    lot.lastAcceptedAtMs.put(UUID.fromString(key), accepted.getLong(key));
                }
            }
            lot.standing = readHold(yaml.getConfigurationSection("lot.standing"));
            ConfigurationSection stale = yaml.getConfigurationSection("lot.stale");
            if (stale != null) {
                for (String key : stale.getKeys(false)) {
                    AuctionLot.Hold hold = readHold(stale.getConfigurationSection(key));
                    if (hold != null) {
                        lot.stale.add(hold);
                    }
                }
            }
            return lot;
        } catch (RuntimeException ex) {
            logger.warning("auction lot.yml unreadable id=" + rawId);
            return null;
        }
    }

    synchronized boolean save(AuctionLot lot) {
        if (lot == null || lot.id == null) {
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("lot.id", lot.id.toString());
        yaml.set("lot.seller-id", lot.sellerId.toString());
        yaml.set("lot.seller-name", lot.sellerName);
        yaml.set("lot.item-label", lot.itemLabel);
        yaml.set("lot.item", Base64.getEncoder().encodeToString(lot.itemBytes));
        yaml.set("lot.min-minor", lot.minMinor);
        yaml.set("lot.phase", lot.phase.name());
        yaml.set("lot.announce-ends-at", lot.announceEndsAtMs);
        yaml.set("lot.bid-ends-at", lot.bidEndsAtMs);
        yaml.set("lot.control-epoch", lot.controlEpoch);
        yaml.set("lot.next-seq", lot.nextSeq);
        yaml.set("lot.sink-done", lot.sinkDone);
        yaml.set("lot.capture-done", lot.captureDone);
        yaml.set("lot.item-delivered", lot.itemDelivered);
        yaml.set("lot.released-tax-holds", new ArrayList<>(lot.releasedTaxHoldIds));
        yaml.set("lot.captured-net-holds", new ArrayList<>(lot.capturedNetHoldIds));
        yaml.set("lot.sink-operation-id", lot.sinkOperationId);
        yaml.set("lot.capture-operation-id", lot.captureOperationId);
        yaml.set("lot.tax-fallback", lot.taxFallback);
        yaml.set("lot.settled-treasury-minor", lot.settledTreasuryMinor);
        yaml.set("lot.settled-burn-minor", lot.settledBurnMinor);
        yaml.set("lot.settled-treasury-fallback", lot.settledTreasuryFallback);
        List<String> participants = new ArrayList<>();
        for (UUID id : lot.participants) {
            participants.add(id.toString());
        }
        yaml.set("lot.participants", participants);
        for (Map.Entry<UUID, Long> entry : lot.lastAcceptedAtMs.entrySet()) {
            yaml.set("lot.last-accepted." + entry.getKey(), entry.getValue());
        }
        writeHold(yaml, "lot.standing", lot.standing);
        int i = 0;
        for (AuctionLot.Hold hold : lot.stale) {
            writeHold(yaml, "lot.stale." + i, hold);
            i++;
        }
        try {
            saveAtomically(yaml, file.toPath());
            return true;
        } catch (IOException ex) {
            logger.warning("auction lot.yml save failed");
            return false;
        }
    }

    private static void saveAtomically(YamlConfiguration yaml, Path target) throws IOException {
        Path dir = target.toAbsolutePath().getParent();
        if (dir == null) {
            throw new IOException("lot.yml has no parent directory");
        }
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "lot.yml.", ".tmp");
        try {
            yaml.save(tmp.toFile());
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    synchronized void clear() {
        if (file.exists() && !file.delete()) {
            logger.warning("auction lot.yml delete failed");
        }
    }

    private static AuctionLot.Hold readHold(ConfigurationSection section) {
        if (section == null || section.getString("player-id") == null) {
            return null;
        }
        AuctionLot.Hold hold = new AuctionLot.Hold();
        hold.seq = section.getInt("seq");
        hold.playerId = UUID.fromString(section.getString("player-id"));
        hold.playerName = section.getString("player-name", "");
        hold.amountMinor = section.getLong("amount-minor");
        hold.taxMinor = section.getLong("tax-minor");
        hold.netMinor = section.getLong("net-minor");
        hold.netHoldId = section.getString("net-hold-id", "");
        hold.taxHoldId = blankToNull(section.getString("tax-hold-id"));
        hold.atMs = section.getLong("at-ms");
        hold.rehold = section.getBoolean("rehold");
        hold.extraNetHoldIds.addAll(section.getStringList("extra-net-hold-ids"));
        hold.extraTaxHoldIds.addAll(section.getStringList("extra-tax-hold-ids"));
        return hold;
    }

    private static void writeHold(YamlConfiguration yaml, String path, AuctionLot.Hold hold) {
        if (hold == null || hold.playerId == null) {
            yaml.set(path, null);
            return;
        }
        yaml.set(path + ".seq", hold.seq);
        yaml.set(path + ".player-id", hold.playerId.toString());
        yaml.set(path + ".player-name", hold.playerName);
        yaml.set(path + ".amount-minor", hold.amountMinor);
        yaml.set(path + ".tax-minor", hold.taxMinor);
        yaml.set(path + ".net-minor", hold.netMinor);
        yaml.set(path + ".net-hold-id", hold.netHoldId);
        yaml.set(path + ".tax-hold-id", hold.taxHoldId);
        yaml.set(path + ".at-ms", hold.atMs);
        yaml.set(path + ".rehold", hold.rehold);
        yaml.set(path + ".extra-net-hold-ids", new ArrayList<>(hold.extraNetHoldIds));
        yaml.set(path + ".extra-tax-hold-ids", new ArrayList<>(hold.extraTaxHoldIds));
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw;
    }
}
