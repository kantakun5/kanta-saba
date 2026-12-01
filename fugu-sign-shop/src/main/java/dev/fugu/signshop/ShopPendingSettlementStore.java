package dev.fugu.signshop;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/**
 * Durable write-ahead store for sign-shop settlements so full-price escrow capture, owner net,
 * treasury transfer, burn, and item delivery complete atomically across crashes or Core outages
 * (BUG-018).
 */
final class ShopPendingSettlementStore {
    static final class PendingSettlement {
        private final String id;
        private final UUID shopId;
        private final UUID actorId;
        private final UUID payerId;
        private final UUID payeeId;
        private final boolean shopSellsItem;
        private final long priceMinor;
        private final long taxMinor;
        private final long netMinor;
        private final long treasuryMinor;
        private final long burnMinor;
        private final String holdId;
        private String treasuryHoldId;
        private boolean captured;
        private boolean burnDone;
        private boolean treasuryDone;
        private boolean taxFallback;
        private boolean itemDelivered;
        private final String itemB64;
        private final long createdAtMs;
        private String chestWorldName;
        private long chestStagedEpoch;

        PendingSettlement(
                String id,
                UUID shopId,
                UUID actorId,
                UUID payerId,
                UUID payeeId,
                boolean shopSellsItem,
                long priceMinor,
                long taxMinor,
                long netMinor,
                long treasuryMinor,
                long burnMinor,
                String holdId,
                String treasuryHoldId,
                boolean captured,
                boolean burnDone,
                boolean treasuryDone,
                boolean taxFallback,
                boolean itemDelivered,
                String itemB64,
                long createdAtMs) {
            this(
                    id,
                    shopId,
                    actorId,
                    payerId,
                    payeeId,
                    shopSellsItem,
                    priceMinor,
                    taxMinor,
                    netMinor,
                    treasuryMinor,
                    burnMinor,
                    holdId,
                    treasuryHoldId,
                    captured,
                    burnDone,
                    treasuryDone,
                    taxFallback,
                    itemDelivered,
                    itemB64,
                    createdAtMs,
                    null,
                    -1L);
        }

        PendingSettlement(
                String id,
                UUID shopId,
                UUID actorId,
                UUID payerId,
                UUID payeeId,
                boolean shopSellsItem,
                long priceMinor,
                long taxMinor,
                long netMinor,
                long treasuryMinor,
                long burnMinor,
                String holdId,
                String treasuryHoldId,
                boolean captured,
                boolean burnDone,
                boolean treasuryDone,
                boolean taxFallback,
                boolean itemDelivered,
                String itemB64,
                long createdAtMs,
                String chestWorldName,
                long chestStagedEpoch) {
            this.id = id;
            this.shopId = shopId;
            this.actorId = actorId;
            this.payerId = payerId;
            this.payeeId = payeeId;
            this.shopSellsItem = shopSellsItem;
            this.priceMinor = priceMinor;
            this.taxMinor = taxMinor;
            this.netMinor = netMinor;
            this.treasuryMinor = treasuryMinor;
            this.burnMinor = burnMinor;
            this.holdId = holdId;
            this.treasuryHoldId = treasuryHoldId;
            this.captured = captured;
            this.burnDone = burnDone;
            this.treasuryDone = treasuryDone;
            this.taxFallback = taxFallback;
            this.itemDelivered = itemDelivered;
            this.itemB64 = itemB64;
            this.createdAtMs = createdAtMs;
            this.chestWorldName = chestWorldName;
            this.chestStagedEpoch = chestStagedEpoch;
        }

        String id() { return id; }
        UUID shopId() { return shopId; }
        UUID actorId() { return actorId; }
        UUID payerId() { return payerId; }
        UUID payeeId() { return payeeId; }
        boolean shopSellsItem() { return shopSellsItem; }
        long priceMinor() { return priceMinor; }
        long taxMinor() { return taxMinor; }
        long netMinor() { return netMinor; }
        long treasuryMinor() { return treasuryMinor; }
        long burnMinor() { return burnMinor; }
        String holdId() { return holdId; }
        String treasuryHoldId() { return treasuryHoldId; }
        void setTreasuryHoldId(String treasuryHoldId) { this.treasuryHoldId = treasuryHoldId; }
        boolean captured() { return captured; }
        void setCaptured(boolean captured) { this.captured = captured; }
        boolean burnDone() { return burnDone; }
        void setBurnDone(boolean burnDone) { this.burnDone = burnDone; }
        boolean treasuryDone() { return treasuryDone; }
        void setTreasuryDone(boolean treasuryDone) { this.treasuryDone = treasuryDone; }
        boolean taxFallback() { return taxFallback; }
        void setTaxFallback(boolean taxFallback) { this.taxFallback = taxFallback; }
        boolean itemDelivered() { return itemDelivered; }
        void setItemDelivered(boolean itemDelivered) { this.itemDelivered = itemDelivered; }
        String itemB64() { return itemB64; }
        long createdAtMs() { return createdAtMs; }
        String chestWorldName() { return chestWorldName; }
        void setChestWorldName(String chestWorldName) { this.chestWorldName = chestWorldName; }
        long chestStagedEpoch() { return chestStagedEpoch; }
        void setChestStagedEpoch(long chestStagedEpoch) { this.chestStagedEpoch = chestStagedEpoch; }

        PendingSettlement copy() {
            return new PendingSettlement(
                    id,
                    shopId,
                    actorId,
                    payerId,
                    payeeId,
                    shopSellsItem,
                    priceMinor,
                    taxMinor,
                    netMinor,
                    treasuryMinor,
                    burnMinor,
                    holdId,
                    treasuryHoldId,
                    captured,
                    burnDone,
                    treasuryDone,
                    taxFallback,
                    itemDelivered,
                    itemB64,
                    createdAtMs,
                    chestWorldName,
                    chestStagedEpoch);
        }
    }

    private final File file;
    private final File backupFile;
    private final Logger logger;
    private final Function<ItemStack, String> encoder;
    private final Function<String, ItemStack> decoder;
    private final BooleanSupplier saveHook;
    private final Map<String, PendingSettlement> entries = new LinkedHashMap<>();

    ShopPendingSettlementStore(File dataFolder, Logger logger) {
        this(
                dataFolder,
                logger,
                stack -> Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()),
                raw -> ItemStack.deserializeBytes(Base64.getDecoder().decode(raw)),
                null);
    }

    ShopPendingSettlementStore(
            File dataFolder,
            Logger logger,
            Function<ItemStack, String> encoder,
            Function<String, ItemStack> decoder,
            BooleanSupplier saveHook) {
        this.file = new File(dataFolder, "pending-settlements.yml");
        this.backupFile = new File(dataFolder, "pending-settlements.yml.bak");
        this.logger = logger;
        this.encoder = encoder;
        this.decoder = decoder;
        this.saveHook = saveHook;
        load();
    }

    synchronized void load() {
        entries.clear();
        File source = file.isFile() ? file : (backupFile.isFile() ? backupFile : null);
        if (source == null) {
            return;
        }
        try {
            YamlConfiguration yaml = ShopYamlFile.read(source);
            ConfigurationSection root = yaml.getConfigurationSection("pending");
            if (root == null) {
                return;
            }
            for (String key : root.getKeys(false)) {
                ConfigurationSection sec = root.getConfigurationSection(key);
                if (sec == null) {
                    continue;
                }
                try {
                    PendingSettlement item =
                            new PendingSettlement(
                                    key,
                                    UUID.fromString(sec.getString("shopId")),
                                    UUID.fromString(sec.getString("actorId")),
                                    UUID.fromString(sec.getString("payerId")),
                                    UUID.fromString(sec.getString("payeeId")),
                                    sec.getBoolean("shopSellsItem"),
                                    sec.getLong("priceMinor"),
                                    sec.getLong("taxMinor"),
                                    sec.getLong("netMinor"),
                                    sec.getLong("treasuryMinor"),
                                    sec.getLong("burnMinor"),
                                    sec.getString("holdId"),
                                    blankToNull(sec.getString("treasuryHoldId")),
                                    sec.getBoolean("captured"),
                                    sec.getBoolean("burnDone"),
                                    sec.getBoolean("treasuryDone"),
                                    sec.getBoolean("taxFallback"),
                                    sec.getBoolean("itemDelivered"),
                                    sec.getString("itemB64", ""),
                                    sec.getLong("createdAtMs"),
                                    blankToNull(sec.getString("chestWorldName")),
                                    sec.getLong("chestStagedEpoch", -1L));
                    entries.put(key, item);
                } catch (RuntimeException ex) {
                    logger.log(Level.WARNING, "skipping corrupt pending settlement id=" + key, ex);
                }
            }
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "failed to load pending-settlements.yml", ex);
        }
    }

    synchronized boolean isEmpty() {
        return entries.isEmpty();
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized List<PendingSettlement> all() {
        List<PendingSettlement> out = new ArrayList<>(entries.size());
        for (PendingSettlement s : entries.values()) {
            out.add(s.copy());
        }
        return out;
    }

    synchronized boolean put(PendingSettlement settlement) {
        return save(settlement);
    }

    synchronized boolean save(PendingSettlement settlement) {
        if (settlement == null || settlement.id() == null || settlement.id().isBlank()) {
            return false;
        }
        PendingSettlement snapshot = settlement.copy();
        PendingSettlement previous = entries.put(snapshot.id(), snapshot);
        if (!save()) {
            if (previous == null) {
                entries.remove(snapshot.id());
            } else {
                entries.put(snapshot.id(), previous);
            }
            return false;
        }
        return true;
    }

    synchronized boolean remove(String id) {
        PendingSettlement previous = entries.remove(id);
        if (previous == null) {
            return true;
        }
        if (!save()) {
            entries.put(id, previous);
            return false;
        }
        return true;
    }

    String encodeItem(ItemStack stack) {
        return encoder.apply(stack);
    }

    ItemStack decodeItem(String encoded) {
        return decoder.apply(encoded);
    }

    private boolean save() {
        if (saveHook != null && !saveHook.getAsBoolean()) {
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (PendingSettlement s : entries.values()) {
            String path = "pending." + s.id();
            yaml.set(path + ".shopId", s.shopId().toString());
            yaml.set(path + ".actorId", s.actorId().toString());
            yaml.set(path + ".payerId", s.payerId().toString());
            yaml.set(path + ".payeeId", s.payeeId().toString());
            yaml.set(path + ".shopSellsItem", s.shopSellsItem());
            yaml.set(path + ".priceMinor", s.priceMinor());
            yaml.set(path + ".taxMinor", s.taxMinor());
            yaml.set(path + ".netMinor", s.netMinor());
            yaml.set(path + ".treasuryMinor", s.treasuryMinor());
            yaml.set(path + ".burnMinor", s.burnMinor());
            yaml.set(path + ".holdId", s.holdId());
            yaml.set(path + ".treasuryHoldId", s.treasuryHoldId());
            yaml.set(path + ".captured", s.captured());
            yaml.set(path + ".burnDone", s.burnDone());
            yaml.set(path + ".treasuryDone", s.treasuryDone());
            yaml.set(path + ".taxFallback", s.taxFallback());
            yaml.set(path + ".itemDelivered", s.itemDelivered());
            yaml.set(path + ".itemB64", s.itemB64());
            yaml.set(path + ".createdAtMs", s.createdAtMs());
            yaml.set(path + ".chestWorldName", s.chestWorldName());
            yaml.set(path + ".chestStagedEpoch", s.chestStagedEpoch());
        }
        try {
            ShopYamlFile.write(file, backupFile, yaml);
            return true;
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "failed to save pending-settlements.yml", ex);
            try {
                Files.deleteIfExists(file.toPath().resolveSibling(file.getName() + ".tmp"));
            } catch (IOException ignored) {
                // best effort
            }
            return false;
        }
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw;
    }
}
