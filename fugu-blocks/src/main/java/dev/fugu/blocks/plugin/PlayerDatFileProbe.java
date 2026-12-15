package dev.fugu.blocks.plugin;

import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.contracts.codec.Sha256;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Real {@code <world>/playerdata/<uuid>.dat} (or modern
 * {@code <world>/players/data/<uuid>.dat}) file probe (B-233b design 3.3):
 * bounded GZIP read of the single canonical candidate, owner-UUID evidence
 * from the structurally parsed NBT values, and the five custom PDC marker
 * families ({@code asset_gen_v1}, {@code save_barrier_nonce}, the three
 * settled receipt key sets). Exactly one canonical file may exist — zero is
 * {@link PlayerDatProbeState#FILE_ABSENT}, two layouts at once, unreadable
 * or corrupt content is {@link PlayerDatProbeState#MULTIPLE_OR_CORRUPT_OR_UNREADABLE},
 * a readable file whose root UUID values belong to another actor is
 * {@link PlayerDatProbeState#OWNER_MISMATCH}.
 *
 * <p>Both the compressed file and the decompressed image are capped at the
 * frozen 4 MiB budget, and the decompressed image must parse as one bounded
 * NBT document (max nesting depth {@value #MAX_NESTING_DEPTH}, max tag count
 * {@value #MAX_TAG_COUNT}, no trailing bytes). Marker/owner evidence is only
 * taken from parsed NBT tag names and string/long/int-array/byte-array
 * payloads — raw substrings elsewhere in the image (byte-array payloads,
 * trailing bytes, unaligned bytes) never count.
 *
 * <p>{@link #preEffectAbsenceProved} is the marker-level NO_EFFECT proof: the
 * probe category and the {@code asset_gen_v1} marker value are unchanged and
 * neither this attempt's save nonce nor its receipt key appears in any
 * structurally parsed NBT name/string. Vanilla autosaves (movement/health)
 * change the whole-file hash without touching custom markers and do not
 * defeat it.
 */
public final class PlayerDatFileProbe {

    // Frozen bounded reads (design 3.3: 4 MiB budget for BOTH compressed and
    // decompressed .dat bytes).
    static final long MAX_FILE_BYTES = 4L * 1024 * 1024;
    static final long MAX_DECOMPRESSED_BYTES = 4L * 1024 * 1024;
    static final int MAX_NESTING_DEPTH = 64;
    static final int MAX_TAG_COUNT = 65_536;

    private static final List<String> MARKER_KEYS = List.of(
            "asset_gen_v1",
            "save_barrier_nonce",
            "settled_material_debits",
            "settled_receipts",
            "settled_place_receipts");

    private static final Pattern ASSET_GEN_PATTERN =
            Pattern.compile("v1\\|(\\d+)\\|(\\d+)\\|([0-9a-f]{64})");

    public record Probe(
            PlayerDatProbeState state,
            Path file,
            String fileSha256,
            String assetGenMarker,
            boolean ownerMatched,
            byte[] decompressed) {

        /**
         * True when this exact text appears inside a structurally parsed NBT
         * tag name or string payload of the decompressed .dat image. Raw
         * substrings in opaque payloads or outside the NBT structure do not
         * count.
         */
        public boolean containsText(String text) {
            if (text == null || text.isEmpty() || decompressed == null) {
                return false;
            }
            try {
                ParsedNbt parsed = parseStructural(decompressed, null);
                for (String candidate : parsed.texts) {
                    if (candidate.contains(text)) {
                        return true;
                    }
                }
            } catch (NbtParseException | RuntimeException ex) {
                return false;
            }
            return false;
        }
    }

    /**
     * Resolves the level (world) root for a Paper world folder. On Paper
     * 26.2 {@code World#getWorldFolder()} returns the dimension folder
     * ({@code <levelRoot>/dimensions/<namespace>/<dimension>}), while player
     * {@code .dat} files live under the level root
     * ({@code <levelRoot>/players/data/<uuid>.dat}). When the normalized path
     * has that dimension shape, the level root is returned; otherwise the
     * passed path is returned unchanged (callers may pass a level root
     * directly). Normalization only -- symlinks are never resolved.
     */
    public static Path resolveLevelRoot(Path worldFolder) {
        Objects.requireNonNull(worldFolder, "worldFolder");
        Path normalized = worldFolder.normalize();
        Path namespaceFolder = normalized.getParent();
        if (namespaceFolder == null || namespaceFolder.getFileName() == null) {
            return worldFolder;
        }
        Path dimensionsFolder = namespaceFolder.getParent();
        if (dimensionsFolder == null || dimensionsFolder.getFileName() == null
                || !"dimensions".equals(dimensionsFolder.getFileName().toString())) {
            return worldFolder;
        }
        Path levelRoot = dimensionsFolder.getParent();
        return levelRoot == null ? worldFolder : levelRoot;
    }

    /** Canonical candidate paths in read order (modern layout first, legacy second). */
    public static List<Path> candidatePaths(Path worldFolder, String uuid) {
        Objects.requireNonNull(worldFolder, "worldFolder");
        Objects.requireNonNull(uuid, "uuid");
        Path levelRoot = resolveLevelRoot(worldFolder);
        return List.of(
                levelRoot.resolve("players").resolve("data").resolve(uuid + ".dat"),
                levelRoot.resolve("playerdata").resolve(uuid + ".dat"));
    }

    public Probe probe(Path worldFolder, String uuid) {
        Objects.requireNonNull(worldFolder, "worldFolder");
        UUID actor;
        try {
            actor = UUID.fromString(uuid);
        } catch (RuntimeException ex) {
            return new Probe(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE,
                    null, null, null, false, null);
        }
        List<Path> present = new ArrayList<>(2);
        for (Path candidate : candidatePaths(worldFolder, uuid)) {
            if (Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(candidate)) {
                present.add(candidate);
            }
        }
        if (present.isEmpty()) {
            return new Probe(PlayerDatProbeState.FILE_ABSENT, null, null, null, false, null);
        }
        if (present.size() > 1) {
            return new Probe(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE,
                    null, null, null, false, null);
        }
        Path file = present.get(0);
        byte[] raw;
        byte[] decompressed;
        ParsedNbt parsed;
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                return corrupt(file);
            }
            raw = Files.readAllBytes(file);
            if (raw.length > MAX_FILE_BYTES) {
                return corrupt(file);
            }
            decompressed = gunzipBounded(raw);
            if (decompressed == null) {
                return corrupt(file);
            }
            parsed = parseStructural(decompressed, actor);
        } catch (IOException | NbtParseException | RuntimeException ex) {
            return corrupt(file);
        }
        if (!parsed.ownerMatched) {
            return new Probe(PlayerDatProbeState.OWNER_MISMATCH,
                    file, Sha256.hex(Sha256.digest(raw)), null, false, decompressed);
        }
        boolean markersPresent = false;
        for (String text : parsed.texts) {
            for (String key : MARKER_KEYS) {
                if (text.contains(key)) {
                    markersPresent = true;
                    break;
                }
            }
            if (markersPresent) {
                break;
            }
        }
        String assetGen = null;
        for (String text : parsed.texts) {
            Matcher matcher = ASSET_GEN_PATTERN.matcher(text);
            if (matcher.find()) {
                assetGen = matcher.group();
                break;
            }
        }
        PlayerDatProbeState state = markersPresent
                ? PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                : PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS;
        return new Probe(state, file, Sha256.hex(Sha256.digest(raw)), assetGen, true, decompressed);
    }

    /**
     * Marker-level proof that an attempt never took effect between two
     * probes: same probe category, same {@code asset_gen_v1} value, and
     * neither the attempt nonce nor its receipt key present in the after
     * image. Unreadable/absent/mismatched after-states never prove absence.
     */
    public static boolean preEffectAbsenceProved(Probe before, Probe after, String saveNonce, String receiptKey) {
        if (before == null || after == null) {
            return false;
        }
        if (after.state() == PlayerDatProbeState.FILE_ABSENT
                || after.state() == PlayerDatProbeState.OWNER_MISMATCH
                || after.state() == PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE) {
            return false;
        }
        if (before.state() != after.state()) {
            return false;
        }
        if (after.state() == PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                && !Objects.equals(before.assetGenMarker(), after.assetGenMarker())) {
            return false;
        }
        if (saveNonce != null && after.containsText(saveNonce)) {
            return false;
        }
        return receiptKey == null || !after.containsText(receiptKey);
    }

    private static Probe corrupt(Path file) {
        return new Probe(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE,
                file, null, null, false, null);
    }

    private static byte[] gunzipBounded(byte[] raw) throws IOException {
        try (InputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(raw));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            long total = 0;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_DECOMPRESSED_BYTES) {
                    return null;
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    // ------------------------------------------------------------------ NBT

    private static final class NbtParseException extends Exception {
        private NbtParseException(String message) {
            super(message);
        }
    }

    /** Structural facts collected while walking one NBT document. */
    private static final class ParsedNbt {
        /** Tag names and string payloads, in document order. */
        final List<String> texts = new ArrayList<>();
        boolean ownerMatched;
    }

    private static ParsedNbt parseStructural(byte[] data, UUID actor) throws NbtParseException {
        return new NbtParser(data, actor).parseDocument();
    }

    /**
     * Bounded structural NBT walker: validates tag types/lengths, nesting
     * depth and total tag count, and collects tag names + string payloads
     * for the marker families. Owner evidence (P2-8) is taken only from the
     * root compound's own lineage tags: a direct root {@code UUID} tag
     * (string, 16-byte array or 4-element int array) or the direct-root
     * {@code UUIDMost}/{@code UUIDLeast} long pair. UUID-shaped values nested
     * inside any child compound, list or array never count as owner evidence.
     */
    private static final class NbtParser {
        private final byte[] data;
        private final UUID actor;
        private final String actorText;
        private final ParsedNbt out = new ParsedNbt();
        private Long rootUuidMost;
        private Long rootUuidLeast;
        private int pos;
        private int tagCount;

        private NbtParser(byte[] data, UUID actor) {
            this.data = data;
            this.actor = actor;
            this.actorText = actor == null ? null : actor.toString();
        }

        private ParsedNbt parseDocument() throws NbtParseException {
            if (data.length == 0) {
                throw new NbtParseException("empty NBT document");
            }
            int rootType = readU8();
            if (rootType != 10) {
                throw new NbtParseException("root tag is not a compound: " + rootType);
            }
            String rootName = readString();
            out.texts.add(rootName);
            if (++tagCount > MAX_TAG_COUNT) {
                throw new NbtParseException("tag count exceeds " + MAX_TAG_COUNT);
            }
            // The root compound itself: only its direct entries are root-direct (P2-8).
            parseCompound(1, true);
            if (pos != data.length) {
                throw new NbtParseException("trailing bytes after root compound: " + (data.length - pos));
            }
            // P2-8: only the direct-root UUIDMost/UUIDLeast long pair (both tags
            // collected at root level above) can complete the lineage evidence.
            if (actor != null && rootUuidMost != null && rootUuidLeast != null
                    && rootUuidMost.longValue() == actor.getMostSignificantBits()
                    && rootUuidLeast.longValue() == actor.getLeastSignificantBits()) {
                out.ownerMatched = true;
            }
            return out;
        }

        /**
         * Parses one payload. {@code rootDirect} is true only for a direct entry of
         * the root compound (depth 1 lineage level); {@code tagName} is that entry's
         * name (null for the root compound itself and for list elements). Owner
         * evidence is accepted only when {@code rootDirect} holds — see the class
         * note on {@link NbtParser}.
         */
        private void parsePayload(int type, int depth, String tagName, boolean rootDirect)
                throws NbtParseException {
            if (++tagCount > MAX_TAG_COUNT) {
                throw new NbtParseException("tag count exceeds " + MAX_TAG_COUNT);
            }
            boolean rootUuidTag = rootDirect && "UUID".equals(tagName);
            switch (type) {
                case 1 -> skip(1);
                case 2 -> skip(2);
                case 3 -> skip(4);
                case 4 -> {
                    long value = readI64();
                    if (rootDirect && "UUIDMost".equals(tagName)) {
                        rootUuidMost = value;
                    } else if (rootDirect && "UUIDLeast".equals(tagName)) {
                        rootUuidLeast = value;
                    }
                }
                case 5 -> skip(4);
                case 6 -> skip(8);
                case 7 -> parseByteArray(rootUuidTag);
                case 8 -> {
                    String value = readString();
                    out.texts.add(value);
                    if (rootUuidTag) {
                        checkOwnerText(value);
                    }
                }
                case 9 -> parseList(depth);
                // Any compound reached as a payload is a nested compound, never the root.
                case 10 -> parseCompound(depth, false);
                case 11 -> parseIntArray(rootUuidTag);
                case 12 -> parseLongArray();
                default -> throw new NbtParseException("unknown tag type " + type);
            }
        }

        private void parseCompound(int depth, boolean isRootCompound) throws NbtParseException {
            if (depth > MAX_NESTING_DEPTH) {
                throw new NbtParseException("nesting depth exceeds " + MAX_NESTING_DEPTH);
            }
            while (true) {
                int type = readU8();
                if (type == 0) {
                    return;
                }
                if (type < 1 || type > 12) {
                    throw new NbtParseException("unknown tag type " + type);
                }
                String name = readString();
                out.texts.add(name);
                // Tag names feed marker detection only; a UUID-shaped name is not
                // owner evidence (P2-8). Only the root compound's direct entries may
                // carry lineage evidence, via parsePayload's rootDirect flag.
                parsePayload(type, depth + 1, name, isRootCompound);
            }
        }

        private void parseList(int depth) throws NbtParseException {
            if (depth > MAX_NESTING_DEPTH) {
                throw new NbtParseException("nesting depth exceeds " + MAX_NESTING_DEPTH);
            }
            int elementType = readU8();
            int length = readI32();
            if (length < 0) {
                throw new NbtParseException("negative list length " + length);
            }
            if (elementType < 0 || elementType > 12) {
                throw new NbtParseException("unknown list element type " + elementType);
            }
            if (length == 0) {
                return;
            }
            if (elementType == 0) {
                throw new NbtParseException("non-empty list with END element type");
            }
            for (int i = 0; i < length; i++) {
                // List elements are nested below their owning tag, never root-direct.
                parsePayload(elementType, depth + 1, null, false);
            }
        }

        private void parseByteArray(boolean rootUuidTag) throws NbtParseException {
            int length = readI32();
            if (length < 0) {
                throw new NbtParseException("negative byte-array length " + length);
            }
            requireRemaining(length);
            if (rootUuidTag && actor != null && length == 16
                    && Arrays.equals(Arrays.copyOfRange(data, pos, pos + length), uuidBytes(actor))) {
                out.ownerMatched = true;
            }
            pos += length;
        }

        private void parseIntArray(boolean rootUuidTag) throws NbtParseException {
            int length = readI32();
            if (length < 0) {
                throw new NbtParseException("negative int-array length " + length);
            }
            long needed = (long) length * 4L;
            if (needed > remaining()) {
                throw new NbtParseException("truncated int array");
            }
            if (rootUuidTag && actor != null && length == 4) {
                long most = actor.getMostSignificantBits();
                long least = actor.getLeastSignificantBits();
                if (readI32At(pos) == (int) (most >> 32)
                        && readI32At(pos + 4) == (int) most
                        && readI32At(pos + 8) == (int) (least >> 32)
                        && readI32At(pos + 12) == (int) least) {
                    out.ownerMatched = true;
                }
            }
            pos += (int) needed;
        }

        private void parseLongArray() throws NbtParseException {
            int length = readI32();
            if (length < 0) {
                throw new NbtParseException("negative long-array length " + length);
            }
            long needed = (long) length * 8L;
            if (needed > remaining()) {
                throw new NbtParseException("truncated long array");
            }
            // Long arrays carry no owner evidence (P2-8): the lineage pair is only
            // the direct-root UUIDMost/UUIDLeast long tags handled in parsePayload.
            pos += (int) needed;
        }

        private void checkOwnerText(String value) {
            if (actor == null || out.ownerMatched) {
                return;
            }
            if (value.equalsIgnoreCase(actorText)) {
                out.ownerMatched = true;
                return;
            }
            try {
                if (actor.equals(UUID.fromString(value))) {
                    out.ownerMatched = true;
                }
            } catch (RuntimeException ignored) {
                // Not a UUID text; no owner evidence from this string.
            }
        }

        private String readString() throws NbtParseException {
            int length = readU16();
            requireRemaining(length);
            String value = decodeModifiedUtf8(data, pos, length);
            pos += length;
            return value;
        }

        private static String decodeModifiedUtf8(byte[] bytes, int offset, int length)
                throws NbtParseException {
            StringBuilder sb = new StringBuilder(length);
            int end = offset + length;
            int i = offset;
            while (i < end) {
                int b0 = bytes[i] & 0xFF;
                if (b0 < 0x80) {
                    sb.append((char) b0);
                    i++;
                } else if ((b0 & 0xE0) == 0xC0) {
                    if (i + 1 >= end) {
                        throw new NbtParseException("truncated modified UTF-8");
                    }
                    int b1 = bytes[i + 1] & 0xFF;
                    if ((b1 & 0xC0) != 0x80) {
                        throw new NbtParseException("malformed modified UTF-8");
                    }
                    sb.append((char) (((b0 & 0x1F) << 6) | (b1 & 0x3F)));
                    i += 2;
                } else if ((b0 & 0xF0) == 0xE0) {
                    if (i + 2 >= end) {
                        throw new NbtParseException("truncated modified UTF-8");
                    }
                    int b1 = bytes[i + 1] & 0xFF;
                    int b2 = bytes[i + 2] & 0xFF;
                    if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80) {
                        throw new NbtParseException("malformed modified UTF-8");
                    }
                    sb.append((char) (((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F)));
                    i += 3;
                } else {
                    throw new NbtParseException("malformed modified UTF-8 lead byte");
                }
            }
            return sb.toString();
        }

        private int remaining() {
            return data.length - pos;
        }

        private void requireRemaining(int needed) throws NbtParseException {
            if (needed < 0 || needed > remaining()) {
                throw new NbtParseException("truncated NBT payload");
            }
        }

        private void skip(int count) throws NbtParseException {
            requireRemaining(count);
            pos += count;
        }

        private int readU8() throws NbtParseException {
            requireRemaining(1);
            return data[pos++] & 0xFF;
        }

        private int readU16() throws NbtParseException {
            requireRemaining(2);
            int value = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return value;
        }

        private int readI32() throws NbtParseException {
            requireRemaining(4);
            int value = readI32At(pos);
            pos += 4;
            return value;
        }

        private long readI64() throws NbtParseException {
            requireRemaining(8);
            long value = readI64At(pos);
            pos += 8;
            return value;
        }

        private int readI32At(int offset) {
            return ((data[offset] & 0xFF) << 24)
                    | ((data[offset + 1] & 0xFF) << 16)
                    | ((data[offset + 2] & 0xFF) << 8)
                    | (data[offset + 3] & 0xFF);
        }

        private long readI64At(int offset) {
            return ((long) readI32At(offset) << 32) | (readI32At(offset + 4) & 0xFFFF_FFFFL);
        }
    }

    static byte[] uuidBytes(UUID uuid) {
        byte[] bytes = new byte[16];
        long most = uuid.getMostSignificantBits();
        long least = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (most >>> (56 - 8 * i));
            bytes[8 + i] = (byte) (least >>> (56 - 8 * i));
        }
        return bytes;
    }

    static byte[] longBytes(long value) {
        byte[] bytes = new byte[8];
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (value >>> (56 - 8 * i));
        }
        return bytes;
    }

    static boolean containsBytes(byte[] haystack, byte[] needle) {
        if (needle == null || needle.length == 0 || haystack.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
