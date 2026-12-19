package dev.fugu.paper.claim;

import dev.fugu.api.delivery.PlayerdataSnapshotReader;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Authoritative {@code .dat} reader (B-238 design §3.4, §7.2): GZIP-NBT read-back of the modern
 * {@code players/data/<uuid>.dat} image on the claim-io worker, with hard size/depth bounds
 * (file {@code <= 8 MiB}, expanded NBT {@code <= 32 MiB}, depth {@code <= 64}).
 *
 * <p>Implements {@link PlayerdataSnapshotReader} for the cross-plugin SPI and additionally
 * exposes the richer {@link Inspection} used by {@code MailboxClaimRunner}: parsed {@code
 * fugu:claim_receipts} tuples, the root UUID, total storage item count, and canonical slot
 * fingerprints that are directly comparable with the live-inventory side of {@link
 * CanonicalSlotFingerprint}. Any resolution or parse failure is {@code AMBIGUOUS_OR_UNREADABLE}
 * (never a readable absence); a simply missing authoritative file is {@code NOT_FOUND}.
 *
 * <p>Player/item PDC entries are located by key name ({@code fugu:claim_save_gen} /
 * {@code fugu:sell_save_gen} / {@code fugu:claim_receipts} at player level, item {@code
 * custom_data} entries per slot) instead of assuming one exact Paper-internal compound layout,
 * so a layout change degrades to unreadable rather than to a wrong-but-plausible image.
 */
public final class PlayerdataNbtInspector implements PlayerdataSnapshotReader {

    public static final long MAX_DAT_BYTES = 8L * 1024 * 1024;
    public static final long MAX_EXPANDED_BYTES = 32L * 1024 * 1024;
    public static final int MAX_NBT_DEPTH = 64;

    public static final String KEY_CLAIM_SAVE_GEN = "fugu:claim_save_gen";
    public static final String KEY_SELL_SAVE_GEN = "fugu:sell_save_gen";
    public static final String KEY_CLAIM_RECEIPTS = "fugu:claim_receipts";
    public static final String KEY_CLAIM_ATTEMPT_ID = "fugu:claim_attempt_id";

    /** One {@code fugu:claim_receipts} tuple (design §3.4.4 legend; {@code sdh} = expected deltas SHA). */
    public record ClaimReceipt(
            String a, String e, String o, String p, String h,
            long bg, long eg, long bc, long d, long m, String sdh) {
        public ClaimReceipt {
            Objects.requireNonNull(a, "a");
            Objects.requireNonNull(e, "e");
            Objects.requireNonNull(o, "o");
            Objects.requireNonNull(p, "p");
            Objects.requireNonNull(h, "h");
            Objects.requireNonNull(sdh, "sdh");
        }

        public Map<String, Object> toCanonicalMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("a", a);
            map.put("e", e);
            map.put("o", o);
            map.put("p", p);
            map.put("h", h);
            map.put("bg", bg);
            map.put("eg", eg);
            map.put("bc", bc);
            map.put("d", d);
            map.put("m", m);
            map.put("sdh", sdh);
            return map;
        }

        public String toJson() {
            return CanonicalJson.encode(toCanonicalMap());
        }
    }

    /** Rich read-back view of one authoritative {@code .dat} image. */
    public record Inspection(
            ReadStatus status,
            UUID playerUuid,
            String savedDatSha256OrNull,
            long claimSaveGen,
            long sellSaveGen,
            Map<Integer, String> slotFingerprintsBySlot,
            List<ClaimReceipt> claimReceipts,
            Set<String> inventoryClaimAttemptIds,
            int totalStorageItemCount,
            Map<String, String> inventoryStringPdcBySlotKey) {
        public Inspection {
            Objects.requireNonNull(status, "status");
            slotFingerprintsBySlot =
                    slotFingerprintsBySlot == null ? Map.of() : Map.copyOf(slotFingerprintsBySlot);
            claimReceipts = claimReceipts == null ? List.of() : List.copyOf(claimReceipts);
            inventoryClaimAttemptIds =
                    inventoryClaimAttemptIds == null ? Set.of() : Set.copyOf(inventoryClaimAttemptIds);
            inventoryStringPdcBySlotKey =
                    inventoryStringPdcBySlotKey == null ? Map.of() : Map.copyOf(inventoryStringPdcBySlotKey);
        }

        public boolean isReadable() {
            return status == ReadStatus.READABLE;
        }

        public String slotFingerprintOrNull(int slotIndex) {
            return slotFingerprintsBySlot.get(slotIndex);
        }

        public String stringPdcOrNull(int slotIndex, String namespacedKey) {
            return inventoryStringPdcBySlotKey.get(slotIndex + "|" + namespacedKey);
        }

        /** The receipt tuple for one attempt, or {@code null} when absent (pruned/never placed). */
        public ClaimReceipt receiptForAttempt(String attemptId) {
            if (attemptId == null) {
                return null;
            }
            for (ClaimReceipt receipt : claimReceipts) {
                if (receipt.a().equals(attemptId)) {
                    return receipt;
                }
            }
            return null;
        }

        static Inspection unreadable(UUID playerUuid) {
            return new Inspection(
                    ReadStatus.AMBIGUOUS_OR_UNREADABLE, playerUuid, null, 0L, 0L,
                    Map.of(), List.of(), Set.of(), 0, Map.of());
        }

        static Inspection notFound(UUID playerUuid) {
            return new Inspection(
                    ReadStatus.NOT_FOUND, playerUuid, null, 0L, 0L,
                    Map.of(), List.of(), Set.of(), 0, Map.of());
        }

        /** Maps to the cross-plugin SPI snapshot (receipts travel under slot {@code -1}). */
        public PlayerdataSnapshot toSnapshot() {
            Map<String, String> pdc = new LinkedHashMap<>(inventoryStringPdcBySlotKey);
            if (!claimReceipts.isEmpty()) {
                pdc.put("-1|" + KEY_CLAIM_RECEIPTS, encodeReceipts(claimReceipts));
            }
            return new PlayerdataSnapshot(
                    status,
                    playerUuid == null ? "" : playerUuid.toString(),
                    savedDatSha256OrNull,
                    claimSaveGen,
                    sellSaveGen,
                    slotFingerprintsBySlot,
                    inventoryClaimAttemptIds,
                    pdc);
        }
    }

    private final Supplier<Path> primaryWorldFolderSupplier;
    private final Executor ioWorker;

    public PlayerdataNbtInspector(Supplier<Path> primaryWorldFolderSupplier, Executor ioWorker) {
        this.primaryWorldFolderSupplier =
                Objects.requireNonNull(primaryWorldFolderSupplier, "primaryWorldFolderSupplier");
        this.ioWorker = ioWorker;
    }

    /** Authoritative modern-layout path for one player under the given world folder. */
    public static Path authoritativePath(Path worldFolder, UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return PlayerdataPaths.resolveAuthoritative(worldFolder, playerUuid);
    }

    @Override
    public CompletableFuture<PlayerdataSnapshot> readAuthoritativeSnapshotAsync(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try {
            return CompletableFuture.supplyAsync(
                    () -> inspect(playerUuid).toSnapshot(), ioWorker);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(PlayerdataSnapshot.unreadable(playerUuid));
        }
    }

    /** Async rich inspection on the claim-io worker. */
    public CompletableFuture<Inspection> inspectAsync(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try {
            return CompletableFuture.supplyAsync(() -> inspect(playerUuid), ioWorker);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(Inspection.unreadable(playerUuid));
        }
    }

    /** Synchronous inspection of the authoritative file. Call only from the io worker. */
    public Inspection inspect(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Path worldFolder;
        try {
            worldFolder = primaryWorldFolderSupplier.get();
        } catch (RuntimeException ex) {
            return Inspection.unreadable(playerUuid);
        }
        if (worldFolder == null) {
            return Inspection.unreadable(playerUuid);
        }
        return inspectFile(authoritativePath(worldFolder, playerUuid), playerUuid);
    }

    /** Inspects an explicit {@code .dat} file (tests and the runner's snapshot source). */
    public static Inspection inspectFile(Path datFile, UUID expectedPlayerUuid) {
        Objects.requireNonNull(datFile, "datFile");
        Objects.requireNonNull(expectedPlayerUuid, "expectedPlayerUuid");
        try {
            if (!Files.isRegularFile(datFile)) {
                return Files.exists(datFile)
                        ? Inspection.unreadable(expectedPlayerUuid)
                        : Inspection.notFound(expectedPlayerUuid);
            }
            long size = Files.size(datFile);
            if (size > MAX_DAT_BYTES) {
                return Inspection.unreadable(expectedPlayerUuid);
            }
            byte[] compressed = Files.readAllBytes(datFile);
            String savedDatSha256 = Sha256.hex(Sha256.digest(compressed));
            byte[] expanded;
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
                expanded = readBounded(in, MAX_EXPANDED_BYTES);
            }
            Object root = parseNbtRoot(expanded);
            if (!(root instanceof Map<?, ?> rootMap)) {
                return Inspection.unreadable(expectedPlayerUuid);
            }
            return fromRoot(castMap(rootMap), expectedPlayerUuid, savedDatSha256);
        } catch (Exception ex) {
            return Inspection.unreadable(expectedPlayerUuid);
        }
    }

    private static Inspection fromRoot(
            Map<String, Object> root, UUID expectedPlayerUuid, String savedDatSha256) {
        UUID rootUuid = rootUuid(root);
        if (rootUuid == null || !rootUuid.equals(expectedPlayerUuid)) {
            return Inspection.unreadable(expectedPlayerUuid);
        }
        // Player-level PDC scalars live outside the Inventory list.
        Map<String, Object> playerScalars = new LinkedHashMap<>();
        collectScalars(root, playerScalars, true, 0);
        long claimSaveGen = scalarLong(playerScalars.get(KEY_CLAIM_SAVE_GEN), 0L);
        long sellSaveGen = scalarLong(playerScalars.get(KEY_SELL_SAVE_GEN), 0L);

        List<ClaimReceipt> receipts = List.of();
        Object receiptsRaw = playerScalars.get(KEY_CLAIM_RECEIPTS);
        if (receiptsRaw instanceof String receiptsJson && !receiptsJson.isBlank()) {
            try {
                receipts = parseReceipts(receiptsJson);
            } catch (RuntimeException ex) {
                return Inspection.unreadable(expectedPlayerUuid);
            }
        }

        Map<Integer, String> fingerprints = new LinkedHashMap<>();
        Map<String, String> stringPdc = new LinkedHashMap<>();
        Set<String> inventoryAttemptIds = new LinkedHashSet<>();
        int totalStorage = 0;
        Object inventory = root.get("Inventory");
        if (inventory instanceof List<?> items) {
            for (Object itemObj : items) {
                if (!(itemObj instanceof Map<?, ?>)) {
                    continue;
                }
                Map<String, Object> item = castMap((Map<?, ?>) itemObj);
                int slot = scalarInt(item.get("Slot"), -1);
                CanonicalSlotFingerprint.SlotTuple tuple = tupleFromNbtItem(slot, item);
                if (slot >= 0) {
                    fingerprints.put(slot, CanonicalSlotFingerprint.fingerprintHex(tuple));
                    if (!tuple.isEmpty()) {
                        for (Map.Entry<String, String> e : stringScalarsOfItem(item).entrySet()) {
                            stringPdc.put(slot + "|" + e.getKey(), e.getValue());
                        }
                        if (!tuple.fuguClaimAttemptId().isEmpty()) {
                            inventoryAttemptIds.add(tuple.fuguClaimAttemptId());
                        }
                        if (slot <= 35) {
                            totalStorage += tuple.amount();
                        }
                    }
                }
            }
        }
        return new Inspection(
                ReadStatus.READABLE,
                expectedPlayerUuid,
                savedDatSha256,
                claimSaveGen,
                sellSaveGen,
                fingerprints,
                receipts,
                inventoryAttemptIds,
                totalStorage,
                stringPdc);
    }

    /** Canonical tuple for one NBT item compound (also used for region-file block entities). */
    static CanonicalSlotFingerprint.SlotTuple tupleFromNbtItem(int slot, Map<String, Object> item) {
        String materialKey = item.get("id") instanceof String s ? s : "";
        int amount = scalarInt(item.get("count"), 1);
        if (amount <= 0) {
            amount = 0;
        }
        Map<String, String> customData = stringScalarsOfItem(item);
        return new CanonicalSlotFingerprint.SlotTuple(
                slot,
                materialKey,
                amount,
                customData.getOrDefault(KEY_CLAIM_ATTEMPT_ID, ""),
                customData.getOrDefault("fugu:trader_equipment", ""),
                customData.getOrDefault("fugumarket:board_item_size", ""),
                customData.getOrDefault("fugumarket:board_item_instrument", ""),
                customData.getOrDefault("fugucombat:dummy_origin_id", ""),
                CanonicalSlotFingerprint.customPdcFingerprintSha256(customData));
    }

    /**
     * String-scalar PDC entries of one item: {@code minecraft:custom_data} component entries
     * merged with legacy {@code tag} compound entries (custom_data wins). Non-scalar entries are
     * rendered with their canonical scalar form so both sides fingerprint identically.
     */
    static Map<String, String> stringScalarsOfItem(Map<String, Object> item) {
        Map<String, String> out = new LinkedHashMap<>();
        Object tag = item.get("tag");
        if (tag instanceof Map<?, ?> tagMap) {
            Object pbv = tagMap.get("PublicBukkitValues");
            if (pbv instanceof Map<?, ?> pbvMap) {
                collectScalarEntries(castMap(pbvMap), out);
            } else {
                collectScalarEntries(castMap(tagMap), out);
            }
        }
        Object components = item.get("components");
        if (components instanceof Map<?, ?> compMap) {
            Object customData = compMap.get("minecraft:custom_data");
            if (customData instanceof Map<?, ?> cd) {
                // Custom-data entries win over legacy tag entries on the same key.
                Map<String, String> fromComponents = new LinkedHashMap<>();
                Object pbv = cd.get("PublicBukkitValues");
                if (pbv instanceof Map<?, ?> pbvMap) {
                    collectScalarEntries(castMap(pbvMap), fromComponents);
                } else {
                    collectScalarEntries(castMap(cd), fromComponents);
                }
                out.putAll(fromComponents);
            }
        }
        return out;
    }

    private static void collectScalarEntries(Map<String, Object> compound, Map<String, String> out) {
        for (Map.Entry<String, Object> e : compound.entrySet()) {
            String scalar = scalarString(e.getValue());
            if (scalar != null) {
                out.put(e.getKey(), scalar);
            }
        }
    }

    /** Collects scalar entries outside {@code Inventory} items (player-level PDC search). */
    private static void collectScalars(
            Object node, Map<String, Object> out, boolean atRootLevel, int depth) {
        if (depth > MAX_NBT_DEPTH || node == null) {
            return;
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String key = String.valueOf(e.getKey());
                Object value = e.getValue();
                if (atRootLevel && "Inventory".equals(key)) {
                    continue;
                }
                String scalar = scalarString(value);
                if (scalar != null && !out.containsKey(key)) {
                    out.put(key, value);
                }
                collectScalars(value, out, false, depth + 1);
                if ("Inventory".equals(key)) {
                    // Never descend into item compounds for player-level keys.
                    // (handled by skipping above when atRootLevel; nested fences below)
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object element : list) {
                collectScalars(element, out, false, depth + 1);
            }
        }
    }

    static String scalarString(Object value) {
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof Byte b) {
            return Byte.toString(b);
        }
        if (value instanceof Short s) {
            return Short.toString(s);
        }
        if (value instanceof Integer i) {
            return Integer.toString(i);
        }
        if (value instanceof Long l) {
            return Long.toString(l);
        }
        if (value instanceof Float f) {
            return Float.toString(f);
        }
        if (value instanceof Double d) {
            return Double.toString(d);
        }
        return null;
    }

    static long scalarLong(Object value, long fallback) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }
        return fallback;
    }

    static int scalarInt(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }
        return fallback;
    }

    private static UUID rootUuid(Map<String, Object> root) {
        Object uuid = root.get("UUID");
        if (uuid instanceof int[] ints && ints.length == 4) {
            long msb = ((long) ints[0] << 32) | (ints[1] & 0xFFFF_FFFFL);
            long lsb = ((long) ints[2] << 32) | (ints[3] & 0xFFFF_FFFFL);
            return new UUID(msb, lsb);
        }
        if (uuid instanceof String s) {
            try {
                return UUID.fromString(s);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------------------------------
    // Receipts JSON (flat array of tuple objects; keys a,e,o,p,h,bg,eg,bc,d,m,sdh)
    // -------------------------------------------------------------------------------------------------

    public static String encodeReceipts(List<ClaimReceipt> receipts) {
        List<Object> array = new ArrayList<>();
        if (receipts != null) {
            for (ClaimReceipt receipt : receipts) {
                array.add(receipt.toCanonicalMap());
            }
        }
        return CanonicalJson.encode(array);
    }

    public static List<ClaimReceipt> parseReceipts(String json) {
        List<ClaimReceipt> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        int cursor = 0;
        while (true) {
            int open = json.indexOf('{', cursor);
            if (open < 0) {
                break;
            }
            int close = matchingBrace(json, open);
            if (close < 0) {
                throw new IllegalArgumentException("malformed claim_receipts object");
            }
            String object = json.substring(open, close + 1);
            out.add(new ClaimReceipt(
                    requireString(object, "a"),
                    requireString(object, "e"),
                    requireString(object, "o"),
                    requireString(object, "p"),
                    requireString(object, "h"),
                    requireLong(object, "bg"),
                    requireLong(object, "eg"),
                    requireLong(object, "bc"),
                    requireLong(object, "d"),
                    requireLong(object, "m"),
                    requireString(object, "sdh")));
            cursor = close + 1;
        }
        return List.copyOf(out);
    }

    private static int matchingBrace(String text, int open) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                if (--depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String requireString(String json, String field) {
        String value = jsonStringField(json, field);
        if (value == null) {
            throw new IllegalArgumentException("claim receipt missing string field " + field);
        }
        return value;
    }

    private static long requireLong(String json, String field) {
        String raw = jsonLongField(json, field);
        if (raw == null) {
            throw new IllegalArgumentException("claim receipt missing long field " + field);
        }
        return Long.parseLong(raw);
    }

    static String jsonStringField(String json, String field) {
        int colon = fieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = q1 + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char next = json.charAt(++i);
                switch (next) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case 'u' -> {
                        if (i + 4 < json.length()) {
                            sb.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                            i += 4;
                        }
                    }
                    default -> sb.append(next);
                }
                continue;
            }
            if (c == '"') {
                return sb.toString();
            }
            sb.append(c);
        }
        return null;
    }

    static String jsonLongField(String json, String field) {
        int colon = fieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        if (end < json.length() && json.charAt(end) == '-') {
            end++;
        }
        int digits = end;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        return end == digits ? null : json.substring(start, end);
    }

    private static int fieldColon(String json, String field) {
        String needle = "\"" + field + "\"";
        int from = 0;
        while (from < json.length()) {
            int i = json.indexOf(needle, from);
            if (i < 0) {
                return -1;
            }
            int cursor = i + needle.length();
            while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                cursor++;
            }
            if (cursor < json.length() && json.charAt(cursor) == ':') {
                return cursor;
            }
            from = i + needle.length();
        }
        return -1;
    }

    // -------------------------------------------------------------------------------------------------
    // Minimal bounded NBT parser (big-endian; model: Map/List/Byte/Short/Integer/Long/Float/
    // Double/String/byte[]/int[]/long[]). Shared with the region-file verifier.
    // -------------------------------------------------------------------------------------------------

    static Object parseNbtRoot(byte[] expanded) throws IOException {
        Objects.requireNonNull(expanded, "expanded");
        NbtReader reader = new NbtReader(new DataInputStream(new ByteArrayInputStream(expanded)));
        int type = reader.readUnsignedByte();
        if (type == 0) {
            throw new IOException("empty NBT");
        }
        reader.readUTF();
        Object root = reader.readPayload(type, 0);
        return root;
    }

    static byte[] inflateBounded(byte[] compressed, int compression, long maxExpanded)
            throws IOException {
        InputStream raw = new ByteArrayInputStream(compressed);
        InputStream in =
                switch (compression) {
                    case 1 -> new GZIPInputStream(raw);
                    case 2 -> new InflaterInputStream(raw);
                    case 3 -> raw;
                    default -> throw new IOException("unsupported compression " + compression);
                };
        try (in) {
            return readBounded(in, maxExpanded);
        }
    }

    static byte[] readBounded(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) >= 0) {
            total += read;
            if (total > maxBytes) {
                throw new IOException("expanded NBT exceeds bound");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> castMap(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static final class NbtReader {
        private final DataInputStream in;
        private long tagCount;

        NbtReader(DataInputStream in) {
            this.in = in;
        }

        int readUnsignedByte() throws IOException {
            int v = in.readUnsignedByte();
            if (++tagCount > 2_000_000L) {
                throw new IOException("NBT tag count bound exceeded");
            }
            return v;
        }

        String readUTF() throws IOException {
            return in.readUTF();
        }

        Object readPayload(int type, int depth) throws IOException {
            if (depth > MAX_NBT_DEPTH) {
                throw new IOException("NBT depth bound exceeded");
            }
            return switch (type) {
                case 1 -> in.readByte();
                case 2 -> in.readShort();
                case 3 -> in.readInt();
                case 4 -> in.readLong();
                case 5 -> in.readFloat();
                case 6 -> in.readDouble();
                case 7 -> {
                    int len = in.readInt();
                    if (len < 0 || len > MAX_EXPANDED_BYTES) {
                        throw new IOException("byte array bound exceeded");
                    }
                    byte[] bytes = new byte[len];
                    in.readFully(bytes);
                    yield bytes;
                }
                case 8 -> in.readUTF();
                case 9 -> {
                    int elementType = in.readUnsignedByte();
                    int len = in.readInt();
                    if (len < 0 || len > 1_000_000) {
                        throw new IOException("list bound exceeded");
                    }
                    List<Object> list = new ArrayList<>(Math.min(len, 4096));
                    if (elementType == 0) {
                        if (len != 0) {
                            throw new IOException("end-typed non-empty list");
                        }
                        yield list;
                    }
                    for (int i = 0; i < len; i++) {
                        list.add(readPayload(elementType, depth + 1));
                    }
                    yield list;
                }
                case 10 -> {
                    Map<String, Object> compound = new LinkedHashMap<>();
                    while (true) {
                        int childType = readUnsignedByte();
                        if (childType == 0) {
                            break;
                        }
                        String name = in.readUTF();
                        compound.put(name, readPayload(childType, depth + 1));
                    }
                    yield compound;
                }
                case 11 -> {
                    int len = in.readInt();
                    if (len < 0 || len > 1_000_000) {
                        throw new IOException("int array bound exceeded");
                    }
                    int[] ints = new int[len];
                    for (int i = 0; i < len; i++) {
                        ints[i] = in.readInt();
                    }
                    yield ints;
                }
                case 12 -> {
                    int len = in.readInt();
                    if (len < 0 || len > 250_000) {
                        throw new IOException("long array bound exceeded");
                    }
                    long[] longs = new long[len];
                    for (int i = 0; i < len; i++) {
                        longs[i] = in.readLong();
                    }
                    yield longs;
                }
                default -> throw new EOFException("unknown NBT tag type " + type);
            };
        }
    }
}
