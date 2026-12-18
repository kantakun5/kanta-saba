package dev.fugu.raid;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Write-ahead journal for raid artifact exchanges ({@code exchange-journal.yml} in the plugin data
 * folder). An entry (target snapshot, amount, currency, unit and operation id) is persisted
 * <em>before</em> any inventory slot is removed, and removal / settlement / return are recorded as
 * separate phases afterwards. Every mutation is saved atomically (temp file + atomic move) before
 * the in-memory state is committed, so a failed save never pretends a phase was recorded.
 *
 * <p>A corrupt file is quarantined with its original bytes preserved (mirroring {@link
 * RaidRecoveryStore}); if quarantine itself fails the journal enters a read-only degraded mode and
 * refuses every save instead of overwriting the unreadable original.
 */
public final class RaidExchangeJournal {

    /** Exchange life-cycle phases, recorded independently of one another. */
    public enum Phase {
        /** Intent (snapshot/amount/id) persisted; removal not yet confirmed. */
        INTENT,
        /** All planned slots were removed and that fact was persisted. */
        REMOVED,
        /** Settlement (or, when {@code removalConfirmed} is false, removal) is unknown. */
        OUTCOME_UNKNOWN,
        /** Settlement was explicitly rejected; returning the confirmed-removed items is pending. */
        RETURN_PENDING,
        /** Return was handed off (inventory/mail/recovery); only journal cleanup may remain. */
        RETURN_HELD,
        /** Settlement confirmed OK; only journal cleanup may remain. */
        SETTLED_OK,
        /** Return completed; only journal cleanup may remain. */
        RETURNED
    }

    /** Per-item return progress, so a replay never re-adds an item that may already be returned. */
    public enum ReturnState {
        PENDING,
        INVENTORY_ATTEMPTED,
        INVENTORY_PARTIAL,
        INVENTORY_DONE,
        MAILED,
        RECOVERY_HELD,
        UNKNOWN_HELD;

        public boolean isDischarged() {
            return this == INVENTORY_DONE
                    || this == MAILED
                    || this == RECOVERY_HELD
                    || this == UNKNOWN_HELD;
        }
    }

    private static final Set<String> SETTLEMENT_OUTCOMES =
            Set.of("", "OK", "EXPLICIT_REJECTED", "OUTCOME_UNKNOWN");

    public record StoredItem(
            String itemB64,
            int count,
            int slotIndex,
            boolean offHand,
            ReturnState returnState,
            String remainderItemB64,
            int remainderCount) {
        public StoredItem {
            if (itemB64 == null || itemB64.isBlank()) {
                throw new IllegalArgumentException("itemB64 must not be blank");
            }
            if (count < 1) {
                throw new IllegalArgumentException("count must be >= 1");
            }
            returnState = returnState == null ? ReturnState.PENDING : returnState;
            remainderItemB64 = remainderItemB64 == null ? "" : remainderItemB64;
            if (returnState == ReturnState.INVENTORY_PARTIAL) {
                if (remainderItemB64.isBlank() || remainderCount < 1) {
                    throw new IllegalArgumentException(
                            "INVENTORY_PARTIAL items require a remainder snapshot");
                }
            } else {
                remainderItemB64 = "";
                remainderCount = 0;
            }
        }

        public StoredItem(String itemB64, int count, int slotIndex, boolean offHand) {
            this(itemB64, count, slotIndex, offHand, ReturnState.PENDING, "", 0);
        }

        public StoredItem withReturnState(ReturnState newState) {
            return new StoredItem(
                    itemB64, count, slotIndex, offHand, newState, remainderItemB64, remainderCount);
        }

        public StoredItem withPartialRemainder(String remainderB64, int remainderAmount) {
            return new StoredItem(
                    itemB64,
                    count,
                    slotIndex,
                    offHand,
                    ReturnState.INVENTORY_PARTIAL,
                    remainderB64,
                    remainderAmount);
        }
    }

    public record Entry(
            String idem,
            UUID playerId,
            String currencyId,
            long minorPerCoin,
            long totalMinor,
            int itemCount,
            long createdAtMillis,
            long updatedAtMillis,
            Phase phase,
            String settlementOutcome,
            boolean removalConfirmed,
            String detail,
            List<StoredItem> items) {
        public Entry {
            if (idem == null || idem.isBlank()) {
                throw new IllegalArgumentException("idem must not be blank");
            }
            Objects.requireNonNull(playerId, "playerId");
            if (currencyId == null || currencyId.isBlank()) {
                throw new IllegalArgumentException("currencyId must not be blank");
            }
            if (minorPerCoin < 1L) {
                throw new IllegalArgumentException("minorPerCoin must be >= 1");
            }
            if (totalMinor < 1L) {
                throw new IllegalArgumentException("totalMinor must be >= 1");
            }
            if (itemCount < 1) {
                throw new IllegalArgumentException("itemCount must be >= 1");
            }
            Objects.requireNonNull(phase, "phase");
            settlementOutcome = settlementOutcome == null ? "" : settlementOutcome;
            if (!SETTLEMENT_OUTCOMES.contains(settlementOutcome)) {
                throw new IllegalArgumentException("unknown settlementOutcome: " + settlementOutcome);
            }
            detail = detail == null ? "" : detail;
            items = items == null ? List.of() : List.copyOf(items);
            if (items.isEmpty()) {
                throw new IllegalArgumentException("items must not be empty");
            }
        }

        public Entry withPhase(
                Phase newPhase, String newSettlementOutcome, boolean newRemovalConfirmed, String newDetail) {
            return withPhase(
                    newPhase,
                    newSettlementOutcome,
                    newRemovalConfirmed,
                    newDetail,
                    System.currentTimeMillis());
        }

        public Entry withPhase(
                Phase newPhase,
                String newSettlementOutcome,
                boolean newRemovalConfirmed,
                String newDetail,
                long updatedAt) {
            return new Entry(
                    idem,
                    playerId,
                    currencyId,
                    minorPerCoin,
                    totalMinor,
                    itemCount,
                    createdAtMillis,
                    updatedAt,
                    newPhase,
                    newSettlementOutcome,
                    newRemovalConfirmed,
                    newDetail,
                    items);
        }

        public Entry withItem(int index, StoredItem newItem) {
            return withItem(index, newItem, System.currentTimeMillis());
        }

        public Entry withItem(int index, StoredItem newItem, long updatedAt) {
            List<StoredItem> copy = new ArrayList<>(items);
            copy.set(index, Objects.requireNonNull(newItem, "newItem"));
            return new Entry(
                    idem,
                    playerId,
                    currencyId,
                    minorPerCoin,
                    totalMinor,
                    itemCount,
                    createdAtMillis,
                    updatedAt,
                    phase,
                    settlementOutcome,
                    removalConfirmed,
                    detail,
                    copy);
        }

        public boolean allItemsDischarged() {
            return items.stream().allMatch(item -> item.returnState().isDischarged());
        }
    }

    interface FileOps {
        void write(Path path, String content) throws IOException;

        void moveAtomicOrReplace(Path source, Path target) throws IOException;

        boolean deleteIfExists(Path path) throws IOException;

        boolean exists(Path path);

        String readString(Path path) throws IOException;

        void createDirectories(Path dir) throws IOException;
    }

    private static final FileOps DEFAULT_FILE_OPS =
            new FileOps() {
                @Override
                public void write(Path path, String content) throws IOException {
                    Files.writeString(path, content, StandardCharsets.UTF_8);
                }

                @Override
                public void moveAtomicOrReplace(Path source, Path target) throws IOException {
                    try {
                        Files.move(
                                source,
                                target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException ex) {
                        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }

                @Override
                public boolean deleteIfExists(Path path) throws IOException {
                    return Files.deleteIfExists(path);
                }

                @Override
                public boolean exists(Path path) {
                    return Files.exists(path);
                }

                @Override
                public String readString(Path path) throws IOException {
                    return Files.readString(path, StandardCharsets.UTF_8);
                }

                @Override
                public void createDirectories(Path dir) throws IOException {
                    Files.createDirectories(dir);
                }
            };

    private static final Comparator<Entry> ENTRY_ORDER =
            Comparator.comparingLong(Entry::createdAtMillis).thenComparing(Entry::idem);

    private final Path storeFile;
    private final Logger logger;
    private final FileOps fileOps;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean loaded;
    private boolean readOnlyDegraded;
    private Path lastQuarantinedPath;

    public RaidExchangeJournal(Path storeFile) {
        this(storeFile, Logger.getLogger(RaidExchangeJournal.class.getName()), DEFAULT_FILE_OPS);
    }

    public RaidExchangeJournal(Path storeFile, Logger logger) {
        this(storeFile, logger, DEFAULT_FILE_OPS);
    }

    RaidExchangeJournal(Path storeFile, Logger logger, FileOps fileOps) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.fileOps = Objects.requireNonNull(fileOps, "fileOps");
    }

    public Path storeFile() {
        return storeFile;
    }

    public synchronized boolean isDegraded() {
        ensureLoadedLocked();
        return readOnlyDegraded;
    }

    public synchronized Path lastQuarantinedPath() {
        return lastQuarantinedPath;
    }

    public synchronized List<Entry> listEntries() {
        ensureLoadedLocked();
        return entries.values().stream().sorted(ENTRY_ORDER).toList();
    }

    public synchronized List<Entry> listForPlayer(UUID playerId) {
        ensureLoadedLocked();
        if (playerId == null) {
            return List.of();
        }
        return entries.values().stream()
                .filter(entry -> playerId.equals(entry.playerId()))
                .sorted(ENTRY_ORDER)
                .toList();
    }

    public synchronized Optional<Entry> find(String idem) {
        ensureLoadedLocked();
        return idem == null ? Optional.empty() : Optional.ofNullable(entries.get(idem));
    }

    /** Persists {@code entry} atomically; the in-memory state changes only after the save succeeds. */
    public synchronized boolean upsert(Entry entry) {
        Objects.requireNonNull(entry, "entry");
        ensureLoadedLocked();
        Map<String, Entry> next = new LinkedHashMap<>(entries);
        next.put(entry.idem(), entry);
        if (!persistLocked(next)) {
            return false;
        }
        entries.clear();
        entries.putAll(next);
        return true;
    }

    public synchronized boolean remove(String idem) {
        ensureLoadedLocked();
        if (idem == null || !entries.containsKey(idem)) {
            return true;
        }
        Map<String, Entry> next = new LinkedHashMap<>(entries);
        next.remove(idem);
        if (!persistLocked(next)) {
            return false;
        }
        entries.clear();
        entries.putAll(next);
        return true;
    }

    public synchronized boolean transition(
            String idem,
            Phase phase,
            String settlementOutcome,
            boolean removalConfirmed,
            String detail) {
        ensureLoadedLocked();
        Entry current = entries.get(idem);
        if (current == null) {
            return false;
        }
        return upsert(current.withPhase(phase, settlementOutcome, removalConfirmed, detail));
    }

    public synchronized boolean updateItem(String idem, int index, StoredItem newItem) {
        ensureLoadedLocked();
        Entry current = entries.get(idem);
        if (current == null || index < 0 || index >= current.items().size()) {
            return false;
        }
        return upsert(current.withItem(index, newItem));
    }

    /** Re-persists the current in-memory snapshot (used on plugin disable). */
    public synchronized boolean flush() {
        ensureLoadedLocked();
        return persistLocked(new LinkedHashMap<>(entries));
    }

    // ---- persistence internals (callers hold the lock) ----

    private void ensureLoadedLocked() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (!fileOps.exists(storeFile)) {
            return;
        }
        final String content;
        try {
            content = fileOps.readString(storeFile);
        } catch (Exception ex) {
            quarantineLocked(ex);
            return;
        }
        if (content == null || content.isBlank()) {
            return;
        }
        try {
            Map<String, Entry> parsed = parse(content);
            entries.clear();
            entries.putAll(parsed);
            readOnlyDegraded = false;
        } catch (Exception ex) {
            quarantineLocked(ex);
        }
    }

    private Map<String, Entry> parse(String content) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(content);
        if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
            throw new IllegalArgumentException("Unsupported exchange-journal.yml version");
        }
        if (!yaml.isConfigurationSection("entries")) {
            throw new IllegalArgumentException("Missing or invalid 'entries' section");
        }
        ConfigurationSection entriesSec = yaml.getConfigurationSection("entries");
        Map<String, Entry> parsed = new LinkedHashMap<>();
        for (String key : entriesSec.getKeys(false)) {
            if (!entriesSec.isConfigurationSection(key)) {
                throw new IllegalArgumentException("Journal entry is not a section: " + key);
            }
            ConfigurationSection sec = entriesSec.getConfigurationSection(key);
            String idem = requireString(sec, "idem");
            UUID playerId = UUID.fromString(requireString(sec, "playerId"));
            String currencyId = requireString(sec, "currencyId");
            long minorPerCoin = requireLong(sec, "minorPerCoin");
            long totalMinor = requireLong(sec, "totalMinor");
            int itemCount = requireInt(sec, "itemCount");
            long createdAt = requireLong(sec, "createdAtMillis");
            long updatedAt = requireLong(sec, "updatedAtMillis");
            Phase phase = Phase.valueOf(requireString(sec, "phase"));
            String settlementOutcome =
                    sec.contains("settlementOutcome") ? requireStringAllowEmpty(sec, "settlementOutcome") : "";
            boolean removalConfirmed =
                    sec.contains("removalConfirmed") ? requireBoolean(sec, "removalConfirmed") : false;
            String detail = sec.contains("detail") ? requireStringAllowEmpty(sec, "detail") : "";
            if (!sec.contains("items") || !sec.isConfigurationSection("items")) {
                throw new IllegalArgumentException("Journal entry items missing for " + idem);
            }
            ConfigurationSection itemsSec = sec.getConfigurationSection("items");
            List<StoredItem> items = new ArrayList<>();
            for (String itemKey : itemsSec.getKeys(false)) {
                if (!itemsSec.isConfigurationSection(itemKey)) {
                    throw new IllegalArgumentException("Journal item is not a section: " + itemKey);
                }
                ConfigurationSection itemSec = itemsSec.getConfigurationSection(itemKey);
                String itemB64 = requireString(itemSec, "itemB64");
                int count = requireInt(itemSec, "count");
                int slotIndex = itemSec.contains("slotIndex") ? requireInt(itemSec, "slotIndex") : -1;
                boolean offHand =
                        itemSec.contains("offHand") ? requireBoolean(itemSec, "offHand") : false;
                ReturnState returnState =
                        itemSec.contains("returnState")
                                ? ReturnState.valueOf(requireString(itemSec, "returnState"))
                                : ReturnState.PENDING;
                String remainderB64 =
                        itemSec.contains("remainderItemB64")
                                ? requireStringAllowEmpty(itemSec, "remainderItemB64")
                                : "";
                int remainderCount =
                        itemSec.contains("remainderCount") ? requireInt(itemSec, "remainderCount") : 0;
                items.add(
                        new StoredItem(
                                itemB64, count, slotIndex, offHand, returnState, remainderB64, remainderCount));
            }
            Entry entry =
                    new Entry(
                            idem,
                            playerId,
                            currencyId,
                            minorPerCoin,
                            totalMinor,
                            itemCount,
                            createdAt,
                            updatedAt,
                            phase,
                            settlementOutcome,
                            removalConfirmed,
                            detail,
                            items);
            if (parsed.putIfAbsent(idem, entry) != null) {
                throw new IllegalArgumentException("Duplicate journal idem: " + idem);
            }
        }
        return parsed;
    }

    private static String requireString(ConfigurationSection sec, String field) {
        if (!sec.isString(field)) {
            throw new IllegalArgumentException("Missing or non-string field: " + field);
        }
        String value = sec.getString(field, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException("Blank field: " + field);
        }
        return value;
    }

    private static String requireStringAllowEmpty(ConfigurationSection sec, String field) {
        if (!sec.isString(field)) {
            throw new IllegalArgumentException("Non-string field: " + field);
        }
        return sec.getString(field, "");
    }

    private static long requireLong(ConfigurationSection sec, String field) {
        if (!sec.isLong(field) && !sec.isInt(field)) {
            throw new IllegalArgumentException("Missing or non-numeric field: " + field);
        }
        return sec.getLong(field);
    }

    private static int requireInt(ConfigurationSection sec, String field) {
        if (!sec.isInt(field) && !sec.isLong(field)) {
            throw new IllegalArgumentException("Missing or non-numeric field: " + field);
        }
        long value = sec.getLong(field);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Integer field out of range: " + field);
        }
        return (int) value;
    }

    private static boolean requireBoolean(ConfigurationSection sec, String field) {
        if (!sec.isBoolean(field)) {
            throw new IllegalArgumentException("Missing or non-boolean field: " + field);
        }
        return sec.getBoolean(field);
    }

    private void quarantineLocked(Exception cause) {
        Path quarantine = nextQuarantinePathLocked();
        try {
            fileOps.moveAtomicOrReplace(storeFile, quarantine);
            lastQuarantinedPath = quarantine;
            readOnlyDegraded = false;
            entries.clear();
            logger.log(
                    Level.SEVERE,
                    "Corrupt or unreadable exchange-journal.yml quarantined from "
                            + storeFile
                            + " to "
                            + quarantine
                            + "; original bytes preserved",
                    cause);
        } catch (Exception quarantineEx) {
            readOnlyDegraded = true;
            entries.clear();
            logger.log(
                    Level.SEVERE,
                    "Failed to load AND failed to quarantine exchange-journal.yml at "
                            + storeFile
                            + "; entering read-only degraded mode (refusing saves)",
                    quarantineEx);
            logger.log(Level.SEVERE, "Original exchange-journal.yml load failure:", cause);
        }
    }

    private Path nextQuarantinePathLocked() {
        String baseName = storeFile.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
        Path candidate = storeFile.resolveSibling(baseName);
        int seq = 1;
        while (fileOps.exists(candidate)) {
            candidate = storeFile.resolveSibling(baseName + "-" + seq++);
        }
        return candidate;
    }

    private boolean persistLocked(Map<String, Entry> snapshot) {
        if (readOnlyDegraded) {
            logger.severe(
                    "Refusing to overwrite exchange-journal.yml while in read-only degraded mode: "
                            + storeFile);
            return false;
        }
        Path tmpFile = storeFile.resolveSibling(storeFile.getFileName().toString() + ".tmp");
        try {
            if (snapshot.isEmpty()) {
                fileOps.deleteIfExists(tmpFile);
                fileOps.deleteIfExists(storeFile);
                return true;
            }
            Path parent = storeFile.getParent();
            if (parent != null) {
                fileOps.createDirectories(parent);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("version", 1);
            List<Entry> sorted = snapshot.values().stream().sorted(ENTRY_ORDER).toList();
            for (int i = 0; i < sorted.size(); i++) {
                Entry entry = sorted.get(i);
                String base = "entries." + i;
                yaml.set(base + ".idem", entry.idem());
                yaml.set(base + ".playerId", entry.playerId().toString());
                yaml.set(base + ".currencyId", entry.currencyId());
                yaml.set(base + ".minorPerCoin", entry.minorPerCoin());
                yaml.set(base + ".totalMinor", entry.totalMinor());
                yaml.set(base + ".itemCount", entry.itemCount());
                yaml.set(base + ".createdAtMillis", entry.createdAtMillis());
                yaml.set(base + ".updatedAtMillis", entry.updatedAtMillis());
                yaml.set(base + ".phase", entry.phase().name());
                yaml.set(base + ".settlementOutcome", entry.settlementOutcome());
                yaml.set(base + ".removalConfirmed", entry.removalConfirmed());
                yaml.set(base + ".detail", entry.detail());
                List<StoredItem> items = entry.items();
                for (int j = 0; j < items.size(); j++) {
                    StoredItem item = items.get(j);
                    String itemBase = base + ".items." + j;
                    yaml.set(itemBase + ".itemB64", item.itemB64());
                    yaml.set(itemBase + ".count", item.count());
                    yaml.set(itemBase + ".slotIndex", item.slotIndex());
                    yaml.set(itemBase + ".offHand", item.offHand());
                    yaml.set(itemBase + ".returnState", item.returnState().name());
                    yaml.set(itemBase + ".remainderItemB64", item.remainderItemB64());
                    yaml.set(itemBase + ".remainderCount", item.remainderCount());
                }
            }
            fileOps.write(tmpFile, yaml.saveToString());
            fileOps.moveAtomicOrReplace(tmpFile, storeFile);
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Failed to save exchange-journal.yml to " + storeFile, ex);
            return false;
        }
    }
}
