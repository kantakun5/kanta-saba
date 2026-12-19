package dev.fugu.qol;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Strict pure-Java verification of a single GZIP player {@code .dat} snapshot (§4.1 (4)).
 *
 * <p>Path resolution mirrors {@code PlayerdataPaths.java:18-37} exactly: up to 8 levels up from the
 * world folder to find {@code <levelRoot>} ({@code players/} directory or {@code level.dat}); when
 * {@code <levelRoot>/players/} exists only the modern {@code players/data/<uuid>.dat} is used
 * (legacy ignored), otherwise {@code playerdata/<uuid>.dat}. Symlink checks are limited to the
 * target {@code .dat} file itself under the level root.
 *
 * <p>{@code player.saveData()} write time and snapshot read time are measured separately
 * ({@code dat_save_write_*} vs {@code dat_snapshot_read_*}).
 */
public final class PlayerDatVerifier {

    public static final String QOL_BUKKIT_VALUES_PREFIX = "fuguqol:";
    public static final String OP_ID_KEY_SUFFIX = "last_qol_op_id";
    public static final String OP_GEN_KEY_SUFFIX = "last_qol_op_gen";

    public record ItemEntry(int slot, String id, int count, int damage, String fingerprint) {}

    public record Metrics(
            double datSaveWriteP95Ms,
            double datSaveWriteMaxMs,
            double datSnapshotReadP95Ms,
            double datSnapshotReadMaxMs,
            long datSaveWriteCount,
            long datSnapshotReadCount) {}

    public record Verification(
            boolean ok,
            String reason,
            int dataVersion,
            int xpLevel,
            float xpProgress,
            Map<Integer, ItemEntry> inventoryBySlot,
            Optional<ItemEntry> offhandRepresentative,
            Map<String, Object> bukkitValues,
            Set<String> bukkitValueKeys) {
        public Verification {
            inventoryBySlot = inventoryBySlot == null ? Map.of() : Map.copyOf(inventoryBySlot);
            offhandRepresentative = offhandRepresentative == null ? Optional.empty() : offhandRepresentative;
            bukkitValues = bukkitValues == null ? Map.of() : Map.copyOf(bukkitValues);
            bukkitValueKeys = bukkitValueKeys == null ? Set.of() : Set.copyOf(bukkitValueKeys);
        }

        static Verification failed(String reason) {
            return new Verification(false, reason, -1, -1, 0f, Map.of(), Optional.empty(), Map.of(), Set.of());
        }

        /** Sum of {@code count} over slots whose item id equals {@code materialId} (namespace-optional). */
        public long countOf(String materialId) {
            long total = 0;
            for (ItemEntry entry : inventoryBySlot.values()) {
                if (materialId != null && materialId.equals(entry.id())) {
                    total += entry.count();
                }
            }
            return total;
        }
    }

    /**
     * Bounded duration series with an O(1) maintained size counter:
     * appends/evictions update the counter in the same synchronized step that mutates the deque.
     */
    private static final class DurationSeries {
        private final ConcurrentLinkedDeque<Double> values = new ConcurrentLinkedDeque<>();
        private int size;

        synchronized void record(double ms) {
            values.addLast(ms);
            size++;
            while (size > 1024) {
                if (values.pollFirst() == null) {
                    break;
                }
                size--;
            }
        }

        synchronized int count() {
            return size;
        }

        synchronized List<Double> snapshot() {
            return new ArrayList<>(values);
        }
    }

    private final DurationSeries saveWriteDurationsMs = new DurationSeries();
    private final DurationSeries snapshotReadDurationsMs = new DurationSeries();

    // ---- path resolution (PlayerdataPaths-compatible) ----

    public static Path resolveLevelRoot(Path worldFolder) {
        Path p = Objects.requireNonNull(worldFolder, "worldFolder").toAbsolutePath().normalize();
        for (int i = 0; i < 8 && p != null; i++) {
            if (Files.isDirectory(p.resolve("players")) || Files.isRegularFile(p.resolve("level.dat"))) {
                return p;
            }
            p = p.getParent();
        }
        return worldFolder.toAbsolutePath().normalize();
    }

    public static Path resolve(Path worldFolder, UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        Path levelRoot = resolveLevelRoot(worldFolder);
        Path modern = levelRoot.resolve("players").resolve("data").resolve(uuid + ".dat");
        if (Files.isRegularFile(modern) || Files.isDirectory(levelRoot.resolve("players"))) {
            return modern;
        }
        return levelRoot.resolve("playerdata").resolve(uuid + ".dat");
    }

    public static boolean isModernLayout(Path worldFolder) {
        Path levelRoot = resolveLevelRoot(worldFolder);
        return Files.isDirectory(levelRoot.resolve("players"));
    }

    /** Symlink guard limited to the {@code .dat} file itself under {@code <levelRoot>}. */
    public static boolean isSafeDatPath(Path levelRoot, Path dat) {
        try {
            if (dat == null || Files.isSymbolicLink(dat) || Files.notExists(dat)) {
                return false;
            }
            Path realDat = dat.toRealPath();
            Path realRoot = levelRoot.toRealPath();
            return realDat.startsWith(realRoot);
        } catch (IOException ex) {
            return false;
        }
    }

    // ---- metrics ----

    public void recordDatSaveWrite(double ms) {
        if (Double.isFinite(ms) && ms >= 0) {
            saveWriteDurationsMs.record(ms);
        }
    }

    public void recordDatSnapshotRead(double ms) {
        if (Double.isFinite(ms) && ms >= 0) {
            snapshotReadDurationsMs.record(ms);
        }
    }

    public <T> T timedSaveWrite(Supplier<T> work) {
        long start = System.nanoTime();
        try {
            return work.get();
        } finally {
            recordDatSaveWrite((System.nanoTime() - start) / 1_000_000.0);
        }
    }

    public Metrics metrics() {
        return new Metrics(
                p95(saveWriteDurationsMs),
                max(saveWriteDurationsMs),
                p95(snapshotReadDurationsMs),
                max(snapshotReadDurationsMs),
                saveWriteDurationsMs.count(),
                snapshotReadDurationsMs.count());
    }

    public double datSaveWriteP95Ms() {
        return p95(saveWriteDurationsMs);
    }

    public double datSaveWriteMaxMs() {
        return max(saveWriteDurationsMs);
    }

    public double datSnapshotReadP95Ms() {
        return p95(snapshotReadDurationsMs);
    }

    public double datSnapshotReadMaxMs() {
        return max(snapshotReadDurationsMs);
    }

    private static double p95(DurationSeries series) {
        return QolDatabase.percentile(series.snapshot(), 0.95);
    }

    private static double max(DurationSeries series) {
        List<Double> snapshot = series.snapshot();
        return snapshot.isEmpty() ? 0.0 : Collections.max(snapshot);
    }

    // ---- snapshot capture ----

    /** Level root derived from a {@code .dat} path by walking its ancestors (players/data/<uuid>.dat). */
    private static Path levelRootOfDat(Path dat) {
        return resolveLevelRoot(dat.toAbsolutePath().normalize());
    }

    private static void requireSafeDatPath(Path levelRoot, Path dat) throws IOException {
        if (!isSafeDatPath(levelRoot, dat)) {
            throw new IOException("unsafe player .dat path (symlink or outside level root): " + dat);
        }
    }

    public byte[] readSnapshot(Path dat) throws IOException {
        long start = System.nanoTime();
        try {
            if (dat == null || Files.notExists(dat) || !Files.isRegularFile(dat)) {
                throw new IOException("player .dat not found: " + dat);
            }
            requireSafeDatPath(levelRootOfDat(dat), dat);
            byte[] bytes = Files.readAllBytes(dat);
            if (bytes.length == 0) {
                throw new IOException("player .dat is empty: " + dat);
            }
            return bytes;
        } finally {
            recordDatSnapshotRead((System.nanoTime() - start) / 1_000_000.0);
        }
    }

    /**
     * Saves the player (timed separately as {@code dat_save_write_*}) then reads the immutable
     * snapshot bytes in the same tick (timed as {@code dat_snapshot_read_*}).
     */
    public byte[] saveAndReadSnapshot(Player player) throws IOException {
        Objects.requireNonNull(player, "player");
        Path worldFolder = primaryWorldFolder(player);
        Path levelRoot = resolveLevelRoot(worldFolder);
        Path dat = resolve(worldFolder, player.getUniqueId());
        timedSaveWrite(
                () -> {
                    player.saveData();
                    return null;
                });
        // The save above may have created the file; the symlink/level-root gate runs before any read.
        requireSafeDatPath(levelRoot, dat);
        return readSnapshot(dat);
    }

    private static Path primaryWorldFolder(Player player) {
        World primary = null;
        if (Bukkit.getServer() != null && !Bukkit.getWorlds().isEmpty()) {
            primary = Bukkit.getWorlds().getFirst();
        }
        if (primary == null) {
            primary = player.getWorld();
        }
        return primary.getWorldFolder().toPath();
    }

    // ---- strict NBT verification ----

    public Verification verify(byte[] gzipBytes) {
        Objects.requireNonNull(gzipBytes, "gzipBytes");
        PureJavaNbt.Tag root;
        try {
            root = PureJavaNbt.parseGzip(gzipBytes);
        } catch (IOException | RuntimeException ex) {
            return Verification.failed("GZIP NBT decode failed: " + ex.getMessage());
        }
        return verify(root);
    }

    public Verification verifyFile(Path dat) {
        if (dat == null || !isSafeDatPath(levelRootOfDat(dat), dat)) {
            return Verification.failed("unsafe player .dat path (symlink or outside level root): " + dat);
        }
        try {
            return verify(readSnapshot(dat));
        } catch (IOException | RuntimeException ex) {
            return Verification.failed("snapshot read failed: " + ex.getMessage());
        }
    }

    public Verification verify(PureJavaNbt.Tag root) {
        if (root == null || !root.isCompound()) {
            return Verification.failed("root is not a compound");
        }
        PureJavaNbt.Tag dataVersion = root.child("DataVersion");
        if (dataVersion == null || dataVersion.type() != PureJavaNbt.TAG_INT) {
            return Verification.failed("DataVersion missing or not TAG_Int");
        }
        PureJavaNbt.Tag xpLevel = root.child("XpLevel");
        if (xpLevel == null || xpLevel.type() != PureJavaNbt.TAG_INT) {
            return Verification.failed("XpLevel missing or not TAG_Int");
        }
        PureJavaNbt.Tag xpP = root.child("XpP");
        if (xpP == null || xpP.type() != PureJavaNbt.TAG_FLOAT) {
            return Verification.failed("XpP missing or not TAG_Float");
        }
        PureJavaNbt.Tag inventoryTag = root.child("Inventory");
        if (inventoryTag == null) {
            return Verification.failed("Inventory missing");
        }
        Map<Integer, ItemEntry> inventory = new LinkedHashMap<>();
        if (inventoryTag.type() == PureJavaNbt.TAG_LIST) {
            PureJavaNbt.ListValue list = inventoryTag.list();
            boolean emptyForm = list.elements().isEmpty() && (list.elementType() == PureJavaNbt.TAG_END || list.elementType() == PureJavaNbt.TAG_COMPOUND);
            if (!list.elements().isEmpty()) {
                if (list.elementType() != PureJavaNbt.TAG_COMPOUND) {
                    return Verification.failed("Inventory element type is not TAG_Compound");
                }
                for (PureJavaNbt.Tag entryTag : list.elements()) {
                    ItemEntry entry = parseItemEntry(entryTag);
                    if (entry == null) {
                        return Verification.failed("Inventory entry malformed (Slot/id/count)");
                    }
                    inventory.put(entry.slot(), entry);
                }
            }
            if (emptyForm && !inventory.isEmpty()) {
                return Verification.failed("Inventory empty-form mismatch");
            }
        } else if (inventoryTag.type() != PureJavaNbt.TAG_END) {
            return Verification.failed("Inventory is neither TAG_List nor empty TAG_End form");
        }

        // Optional equipment compound: when present it must be a compound; its offhand is the
        // single representative (no double counting with Inventory Slot -106).
        Optional<ItemEntry> offhand = Optional.empty();
        PureJavaNbt.Tag equipment = root.child("equipment");
        if (equipment != null) {
            if (!equipment.isCompound()) {
                return Verification.failed("equipment present but not TAG_Compound");
            }
            PureJavaNbt.Tag equipmentOffhand = equipment.child("offhand");
            if (equipmentOffhand != null) {
                ItemEntry parsed = parseItemEntry(equipmentOffhand, -106);
                if (parsed == null) {
                    return Verification.failed("equipment.offhand malformed");
                }
                offhand = Optional.of(parsed);
            }
        }
        if (offhand.isEmpty()) {
            ItemEntry legacy = inventory.get(-106);
            if (legacy != null) {
                offhand = Optional.of(legacy);
            }
        }

        Map<String, Object> bukkitValues = new LinkedHashMap<>();
        PureJavaNbt.Tag bukkitValuesTag = root.child("BukkitValues");
        if (bukkitValuesTag != null) {
            if (!bukkitValuesTag.isCompound()) {
                return Verification.failed("BukkitValues present but not TAG_Compound");
            }
            for (PureJavaNbt.Tag child : bukkitValuesTag.compound().values()) {
                Object value =
                        switch (child.type()) {
                            case PureJavaNbt.TAG_STRING -> child.stringValue("");
                            case PureJavaNbt.TAG_LONG -> child.longValue(0L);
                            case PureJavaNbt.TAG_INT -> child.intValue(0);
                            case PureJavaNbt.TAG_BYTE -> child.byteValue((byte) 0);
                            case PureJavaNbt.TAG_SHORT -> ((Number) child.value()).shortValue();
                            case PureJavaNbt.TAG_FLOAT -> child.floatValue(0f);
                            case PureJavaNbt.TAG_DOUBLE -> ((Number) child.value()).doubleValue();
                            default -> child;
                        };
                bukkitValues.put(child.name(), value);
            }
        }

        return new Verification(
                true,
                "ok",
                dataVersion.intValue(-1),
                xpLevel.intValue(-1),
                xpP.floatValue(0f),
                inventory,
                offhand,
                bukkitValues,
                bukkitValues.keySet());
    }

    private static ItemEntry parseItemEntry(PureJavaNbt.Tag tag) {
        if (tag == null || !tag.isCompound()) {
            return null;
        }
        PureJavaNbt.Tag slot = tag.child("Slot");
        if (slot == null || slot.type() != PureJavaNbt.TAG_BYTE) {
            return null;
        }
        return parseItemEntry(tag, slot.byteValue((byte) 0));
    }

    private static ItemEntry parseItemEntry(PureJavaNbt.Tag tag, int slot) {
        if (tag == null || !tag.isCompound()) {
            return null;
        }
        PureJavaNbt.Tag id = tag.child("id");
        PureJavaNbt.Tag count = tag.child("count");
        if (id == null || id.type() != PureJavaNbt.TAG_STRING || id.stringValue("").isBlank()) {
            return null;
        }
        if (count == null || count.type() != PureJavaNbt.TAG_INT || count.intValue(0) <= 0) {
            return null;
        }
        int damage = extractDamage(tag);
        return new ItemEntry(slot, id.stringValue(""), count.intValue(0), damage, fingerprint(tag));
    }

    private static int extractDamage(PureJavaNbt.Tag item) {
        PureJavaNbt.Tag components = item.child("components");
        if (components != null && components.isCompound()) {
            PureJavaNbt.Tag damage = components.child("minecraft:damage");
            if (damage != null && damage.type() == PureJavaNbt.TAG_INT) {
                return damage.intValue(0);
            }
        }
        PureJavaNbt.Tag legacyDamage = item.child("Damage");
        if (legacyDamage != null && legacyDamage.type() == PureJavaNbt.TAG_SHORT) {
            return legacyDamage.intValue(0);
        }
        return 0;
    }

    /**
     * Pure-Java normalized item fingerprint. {@code Damage == 0} omission is normalized:
     * {@code components."minecraft:damage" == 0} is dropped (absent means 0), as is a legacy
     * {@code Damage} short of 0; an emptied {@code components} compound is dropped entirely.
     */
    public static String fingerprint(PureJavaNbt.Tag itemTag) {
        StringBuilder out = new StringBuilder();
        appendCanonical(out, normalizeDamage(itemTag));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(out.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static PureJavaNbt.Tag normalizeDamage(PureJavaNbt.Tag item) {
        if (item == null || !item.isCompound()) {
            return item;
        }
        Map<String, PureJavaNbt.Tag> children = new LinkedHashMap<>();
        for (PureJavaNbt.Tag child : item.compound().values()) {
            if ("Damage".equals(child.name()) && child.type() == PureJavaNbt.TAG_SHORT && child.intValue(0) == 0) {
                continue;
            }
            if ("components".equals(child.name()) && child.isCompound()) {
                Map<String, PureJavaNbt.Tag> components = new LinkedHashMap<>(child.compound());
                PureJavaNbt.Tag damage = components.get("minecraft:damage");
                if (damage != null && damage.type() == PureJavaNbt.TAG_INT && damage.intValue(0) == 0) {
                    components.remove("minecraft:damage");
                }
                if (components.isEmpty()) {
                    continue;
                }
                children.put("components", PureJavaNbt.Tag.ofCompound("components", components));
                continue;
            }
            children.put(child.name(), child);
        }
        return PureJavaNbt.Tag.ofCompound(item.name(), children);
    }

    private static void appendCanonical(StringBuilder out, PureJavaNbt.Tag tag) {
        if (tag == null) {
            out.append("null;");
            return;
        }
        out.append(tag.type()).append(':');
        switch (tag.type()) {
            case PureJavaNbt.TAG_BYTE -> out.append(tag.byteValue((byte) 0)).append(';');
            case PureJavaNbt.TAG_SHORT -> out.append(((Number) tag.value()).shortValue()).append(';');
            case PureJavaNbt.TAG_INT -> out.append(tag.intValue(0)).append(';');
            case PureJavaNbt.TAG_LONG -> out.append(tag.longValue(0L)).append(';');
            case PureJavaNbt.TAG_FLOAT -> out.append(Float.toString(tag.floatValue(0f))).append(';');
            case PureJavaNbt.TAG_DOUBLE -> out.append(Double.toString(((Number) tag.value()).doubleValue())).append(';');
            case PureJavaNbt.TAG_BYTE_ARRAY -> out.append(HexFormat.of().formatHex(tag.byteArray())).append(';');
            case PureJavaNbt.TAG_STRING -> out.append(tag.stringValue("").length()).append(':').append(tag.stringValue("")).append(';');
            case PureJavaNbt.TAG_LIST -> {
                PureJavaNbt.ListValue list = tag.list();
                out.append(list.elementType()).append('[');
                for (PureJavaNbt.Tag element : list.elements()) {
                    appendCanonical(out, element);
                }
                out.append(']');
            }
            case PureJavaNbt.TAG_COMPOUND -> {
                List<String> keys = new ArrayList<>(tag.compound().keySet());
                Collections.sort(keys);
                out.append('{');
                for (String key : keys) {
                    out.append(key.length()).append(':').append(key).append('=');
                    appendCanonical(out, tag.compound().get(key));
                }
                out.append('}');
            }
            case PureJavaNbt.TAG_INT_ARRAY -> {
                out.append('[');
                for (int v : tag.intArray()) {
                    out.append(v).append(',');
                }
                out.append(']');
            }
            case PureJavaNbt.TAG_LONG_ARRAY -> {
                out.append('[');
                for (long v : (long[]) tag.value()) {
                    out.append(v).append(',');
                }
                out.append(']');
            }
            default -> out.append("end;");
        }
    }

    // ---- BukkitValues op-stamp verification ----

    /** QoL op stamp: {@code fuguqol:last_qol_op_id:STRING} + {@code fuguqol:last_qol_op_gen:LONG} (strict types). */
    public boolean verifyQolOpStamp(Verification verification, String expectedOpId, long expectedOpGen) {
        return verifyOpStamp(verification, QOL_BUKKIT_VALUES_PREFIX, OP_ID_KEY_SUFFIX, OP_GEN_KEY_SUFFIX, expectedOpId, expectedOpGen);
    }

    public boolean verifyOpStamp(
            Verification verification, String prefix, String opIdSuffix, String opGenSuffix, String expectedOpId, long expectedOpGen) {
        if (verification == null || !verification.ok()) {
            return false;
        }
        Object id = verification.bukkitValues().get(prefix + opIdSuffix);
        Object gen = verification.bukkitValues().get(prefix + opGenSuffix);
        return expectedOpId != null && expectedOpId.equals(id) && gen instanceof Long g && g == expectedOpGen;
    }

    /** Canonical verification helper used by tests: sorted inventory slots for deterministic assertions. */
    public static List<Integer> sortedSlots(Verification verification) {
        List<Integer> slots = new ArrayList<>(verification.inventoryBySlot().keySet());
        Collections.sort(slots);
        return slots;
    }

    public static List<ItemEntry> sortedInventory(Verification verification) {
        List<ItemEntry> entries = new ArrayList<>(verification.inventoryBySlot().values());
        entries.sort(Comparator.comparingInt(ItemEntry::slot));
        return entries;
    }
}
