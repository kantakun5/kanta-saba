package dev.fugu.signshop;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Persistent atomic YAML ledger of completed sign-shop trades.
 *
 * <p>Keeps the newest {@value #MAX_ENTRIES} records in {@code sales-ledger.yml}. Writes go through
 * {@link ShopYamlFile#write(File, File, YamlConfiguration)} (temp file + one-generation backup +
 * atomic replace). On unreadable load, the corrupt file is quarantined as
 * {@code sales-ledger.yml.corrupt-<ts>} and recovery is attempted from {@code .bak}.
 */
public final class ShopSalesLedger {
    public static final int MAX_ENTRIES = 500;

    public record SaleRecord(
            String id,
            UUID shopId,
            UUID ownerId,
            String ownerName,
            UUID actorId,
            String actorName,
            ShopMode mode,
            String material,
            String itemNameJa,
            int quantity,
            long grossMinor,
            long taxMinor,
            long netMinor,
            long timestampMs,
            boolean unreadOffline) {
        public SaleRecord {
            id = (id == null || id.isBlank()) ? UUID.randomUUID().toString() : id.trim();
            Objects.requireNonNull(shopId, "shopId");
            Objects.requireNonNull(ownerId, "ownerId");
            ownerName = (ownerName == null || ownerName.isBlank()) ? "?" : ownerName;
            Objects.requireNonNull(actorId, "actorId");
            actorName = (actorName == null || actorName.isBlank()) ? "?" : actorName;
            mode = mode == null ? ShopMode.SELL : mode;
            material = (material == null || material.isBlank()) ? "AIR" : material.trim();
            itemNameJa =
                    (itemNameJa == null || itemNameJa.isBlank()) ? material : itemNameJa.trim();
            quantity = Math.max(1, quantity);
            grossMinor = Math.max(0L, grossMinor);
            taxMinor = Math.max(0L, taxMinor);
            netMinor = Math.max(0L, netMinor);
            timestampMs = Math.max(0L, timestampMs);
        }

        public SaleRecord withUnreadOffline(boolean unread) {
            return new SaleRecord(
                    id,
                    shopId,
                    ownerId,
                    ownerName,
                    actorId,
                    actorName,
                    mode,
                    material,
                    itemNameJa,
                    quantity,
                    grossMinor,
                    taxMinor,
                    netMinor,
                    timestampMs,
                    unread);
        }
    }

    public record OfflineSummary(
            int sellCount,
            long sellNetMinor,
            int buyCount,
            long buyGrossMinor,
            int distinctItems) {
        public static final OfflineSummary EMPTY = new OfflineSummary(0, 0L, 0, 0L, 0);

        public int totalTrades() {
            return sellCount + buyCount;
        }
    }

    public record OwnerTotals(
            int sellCount, long sellNetMinor, int buyCount, long buyGrossMinor) {
        public static final OwnerTotals EMPTY = new OwnerTotals(0, 0L, 0, 0L);

        public int totalTrades() {
            return sellCount + buyCount;
        }
    }

    private final File file;
    private final File backupFile;
    private final Logger logger;
    private final int maxEntries;
    private final List<SaleRecord> entries = new ArrayList<>();

    public ShopSalesLedger(File file, Logger logger) {
        this(file, logger, MAX_ENTRIES);
    }

    ShopSalesLedger(File file, Logger logger, int maxEntries) {
        this.file = Objects.requireNonNull(file, "file");
        File parent = file.getParentFile();
        this.backupFile =
                new File(parent == null ? new File(".") : parent, file.getName() + ".bak");
        this.logger = logger != null ? logger : Logger.getLogger(ShopSalesLedger.class.getName());
        this.maxEntries = Math.max(1, maxEntries);
        load();
    }

    public synchronized void load() {
        if (!file.isFile()) {
            if (backupFile.isFile()) {
                if (loadFrom(backupFile)) {
                    logger.warning(
                            "sales-ledger.yml missing; recovered from " + backupFile.getName());
                    return;
                }
                logger.warning(
                        "sales-ledger.yml missing and backup unreadable; starting empty");
            }
            entries.clear();
            return;
        }
        if (loadFrom(file)) {
            return;
        }
        logger.warning("Failed to load " + file.getName() + "; preserving corrupt copy");
        preserveCorrupt(file);
        if (backupFile.isFile() && loadFrom(backupFile)) {
            logger.warning("Recovered sales ledger from " + backupFile.getName());
            return;
        }
        entries.clear();
    }

    public synchronized void record(SaleRecord rec) {
        if (rec == null) {
            return;
        }
        entries.add(rec);
        trimToCap();
        save();
    }

    public synchronized OfflineSummary consumeOfflineSummary(UUID ownerId) {
        if (ownerId == null || entries.isEmpty()) {
            return OfflineSummary.EMPTY;
        }
        int sellCount = 0;
        long sellNetMinor = 0L;
        int buyCount = 0;
        long buyGrossMinor = 0L;
        Set<String> items = new HashSet<>();
        List<SaleRecord> snapshot = new ArrayList<>(entries);
        boolean changed = false;
        for (int i = 0; i < entries.size(); i++) {
            SaleRecord rec = entries.get(i);
            if (!rec.unreadOffline() || !ownerId.equals(rec.ownerId())) {
                continue;
            }
            if (rec.mode() == ShopMode.SELL) {
                sellCount++;
                sellNetMinor = saturatingAdd(sellNetMinor, rec.netMinor());
            } else {
                buyCount++;
                buyGrossMinor = saturatingAdd(buyGrossMinor, rec.grossMinor());
            }
            String itemKey =
                    (rec.itemNameJa() != null && !rec.itemNameJa().isBlank())
                            ? rec.itemNameJa()
                            : rec.material();
            items.add(itemKey);
            entries.set(i, rec.withUnreadOffline(false));
            changed = true;
        }
        if (!changed) {
            return OfflineSummary.EMPTY;
        }
        if (!save()) {
            entries.clear();
            entries.addAll(snapshot);
            return OfflineSummary.EMPTY;
        }
        return new OfflineSummary(
                sellCount, sellNetMinor, buyCount, buyGrossMinor, items.size());
    }

    /** Peek: whether any unread offline trade exists for the owner. Never consumes or saves. */
    public synchronized boolean hasUnreadOffline(UUID ownerId) {
        if (ownerId == null || entries.isEmpty()) {
            return false;
        }
        for (SaleRecord rec : entries) {
            if (rec.unreadOffline() && ownerId.equals(rec.ownerId())) {
                return true;
            }
        }
        return false;
    }

    public synchronized List<SaleRecord> recentForOwner(UUID ownerId, int limit) {
        if (ownerId == null || limit <= 0 || entries.isEmpty()) {
            return List.of();
        }
        List<SaleRecord> out = new ArrayList<>(Math.min(limit, entries.size()));
        for (int i = entries.size() - 1; i >= 0 && out.size() < limit; i--) {
            SaleRecord rec = entries.get(i);
            if (ownerId.equals(rec.ownerId())) {
                out.add(rec);
            }
        }
        return List.copyOf(out);
    }

    public synchronized OwnerTotals totalsForOwner(UUID ownerId) {
        if (ownerId == null || entries.isEmpty()) {
            return OwnerTotals.EMPTY;
        }
        int sellCount = 0;
        long sellNetMinor = 0L;
        int buyCount = 0;
        long buyGrossMinor = 0L;
        for (SaleRecord rec : entries) {
            if (!ownerId.equals(rec.ownerId())) {
                continue;
            }
            if (rec.mode() == ShopMode.SELL) {
                sellCount++;
                sellNetMinor = saturatingAdd(sellNetMinor, rec.netMinor());
            } else {
                buyCount++;
                buyGrossMinor = saturatingAdd(buyGrossMinor, rec.grossMinor());
            }
        }
        return new OwnerTotals(sellCount, sellNetMinor, buyCount, buyGrossMinor);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized List<SaleRecord> all() {
        return List.copyOf(entries);
    }

    private boolean loadFrom(File source) {
        List<SaleRecord> loaded = new ArrayList<>();
        try {
            if (source.length() == 0L) {
                throw new IOException("empty file");
            }
            YamlConfiguration yaml = ShopYamlFile.read(source);
            if (yaml.contains("entries") && !yaml.isList("entries")) {
                throw new IllegalArgumentException("entries must be a list");
            }
            List<?> rawAll = yaml.getList("entries");
            List<Map<?, ?>> rawList = yaml.getMapList("entries");
            if (rawAll != null && rawAll.size() != rawList.size()) {
                throw new IllegalArgumentException("entries contains non-map item");
            }
            for (Map<?, ?> map : rawList) {
                loaded.add(fromMap(map));
            }
        } catch (Exception ex) {
            logger.log(
                    Level.SEVERE,
                    "Failed to parse " + source.getName() + ": " + ex.getMessage(),
                    ex);
            return false;
        }
        entries.clear();
        entries.addAll(loaded);
        trimToCap();
        return true;
    }

    private void preserveCorrupt(File source) {
        Path src = source.toPath();
        Path target = src.resolveSibling(source.getName() + ".corrupt-" + System.currentTimeMillis());
        try {
            Files.move(src, target, StandardCopyOption.REPLACE_EXISTING);
            logger.warning("Preserved unreadable " + source.getName() + " as " + target.getFileName());
        } catch (IOException moveEx) {
            try {
                Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
                logger.warning(
                        "Copied unreadable " + source.getName() + " as " + target.getFileName());
            } catch (IOException copyEx) {
                logger.log(
                        Level.WARNING,
                        "Could not preserve unreadable " + source.getName(),
                        copyEx);
            }
        }
    }

    private void trimToCap() {
        if (entries.size() > maxEntries) {
            entries.subList(0, entries.size() - maxEntries).clear();
        }
    }

    private boolean save() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("version", 1);
        List<Map<String, Object>> serialized = new ArrayList<>(entries.size());
        for (SaleRecord rec : entries) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rec.id());
            m.put("shopId", rec.shopId().toString());
            m.put("ownerId", rec.ownerId().toString());
            m.put("ownerName", rec.ownerName());
            m.put("actorId", rec.actorId().toString());
            m.put("actorName", rec.actorName());
            m.put("mode", rec.mode().name());
            m.put("material", rec.material());
            m.put("itemNameJa", rec.itemNameJa());
            m.put("quantity", rec.quantity());
            m.put("grossMinor", rec.grossMinor());
            m.put("taxMinor", rec.taxMinor());
            m.put("netMinor", rec.netMinor());
            m.put("timestampMs", rec.timestampMs());
            m.put("unreadOffline", rec.unreadOffline());
            serialized.add(m);
        }
        yaml.set("entries", serialized);
        try {
            ShopYamlFile.write(file, backupFile, yaml);
            return true;
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to save " + file.getName(), ex);
            return false;
        }
    }

    private static SaleRecord fromMap(Map<?, ?> map) {
        if (map == null) {
            throw new IllegalArgumentException("null sale entry");
        }
        String id = asString(map.get("id"), null);
        UUID shopId = UUID.fromString(requireString(map, "shopId"));
        UUID ownerId = UUID.fromString(requireString(map, "ownerId"));
        String ownerName = asString(map.get("ownerName"), "?");
        UUID actorId = UUID.fromString(requireString(map, "actorId"));
        String actorName = asString(map.get("actorName"), "?");
        ShopMode mode = ShopMode.fromStored(asString(map.get("mode"), "SELL"));
        String material = asString(map.get("material"), "AIR");
        String itemNameJa = asString(map.get("itemNameJa"), material);
        int quantity = asInt(map.get("quantity"), 1);
        long grossMinor = asLong(map.get("grossMinor"), 0L);
        long taxMinor = asLong(map.get("taxMinor"), 0L);
        long netMinor = asLong(map.get("netMinor"), 0L);
        long timestampMs = asLong(map.get("timestampMs"), 0L);
        boolean unreadOffline = asBoolean(map.get("unreadOffline"), false);
        return new SaleRecord(
                id,
                shopId,
                ownerId,
                ownerName,
                actorId,
                actorName,
                mode,
                material,
                itemNameJa,
                quantity,
                grossMinor,
                taxMinor,
                netMinor,
                timestampMs,
                unreadOffline);
    }

    private static String requireString(Map<?, ?> map, String key) {
        Object val = map.get(key);
        if (val == null) {
            throw new IllegalArgumentException("missing " + key);
        }
        String s = val.toString().trim();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("blank " + key);
        }
        return s;
    }

    private static String asString(Object val, String fallback) {
        return val == null ? fallback : val.toString();
    }

    private static int asInt(Object val, int fallback) {
        if (val == null) {
            return fallback;
        }
        if (val instanceof Number n) {
            return n.intValue();
        }
        return Integer.parseInt(val.toString().trim());
    }

    private static long asLong(Object val, long fallback) {
        if (val == null) {
            return fallback;
        }
        if (val instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(val.toString().trim());
    }

    private static boolean asBoolean(Object val, boolean fallback) {
        if (val == null) {
            return fallback;
        }
        if (val instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(val.toString().trim());
    }

    private static long saturatingAdd(long a, long b) {
        if (b > 0L && a > Long.MAX_VALUE - b) {
            return Long.MAX_VALUE;
        }
        return a + b;
    }
}
