package dev.fugu.blocks.world;

import dev.fugu.blocks.codec.ChunkPdcCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipException;

/**
 * Bounded off-thread {@code .mca} reader (B-233b design 2.4 contract I): reads exactly one
 * chunk sector from a region file, decompresses it under frozen budgets, structurally parses
 * the chunk NBT, verifies the signed section-{@code Y} tags through
 * {@link McaSectionVerifier}, decodes the target cell out of {@code block_states}
 * palette/bit-pack, and reads the chunk-PDC mirror ({@code mirror_gen}/{@code intent_id})
 * through {@link ChunkPdcCodec}.
 *
 * <p>Chunk PDC markers are collected structurally from any compound in the chunk NBT (the
 * Paper container compound name is fixed by preflight measurement, so the reader deliberately
 * does not depend on one guessed root tag name): keys {@code fugu_blocks:chunk_gen} (LONG),
 * {@code fugu_blocks:chunk_palette_v1} (STRING index JSON) and
 * {@code fugu_blocks:chunk_palette_part_<i>} (BYTE_ARRAY parts). A marker appearing twice with
 * different values is a decode failure, never a best-effort pick.
 *
 * <p>All {@code observe*}/{@code verify*} entry points are fail-closed: unreadable, corrupt,
 * mismatched or absent data yields {@code proved() == false} with violations spelled out —
 * they never fabricate a success from expected values and never throw for I/O or format
 * problems (only for null arguments).
 */
public final class RegionMcaFileReader {
    private RegionMcaFileReader() {}

    /** Frozen compressed/decompressed chunk budgets (design: 4 MiB each). */
    public static final int MAX_COMPRESSED_BYTES = 4 * 1024 * 1024;
    public static final int MAX_DECOMPRESSED_BYTES = 4 * 1024 * 1024;
    public static final int MAX_TAG_COUNT = 65_536;
    public static final int MAX_NESTING_DEPTH = 32;
    public static final int MAX_ARRAY_LENGTH = 65_536;
    private static final int REGION_HEADER_BYTES = 8_192;

    /** Strict read failure (corrupt/truncated/over-budget). Verification never propagates it. */
    public static final class McaReadException extends IOException {
        public McaReadException(String message) {
            super(message);
        }

        public McaReadException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** One parsed NBT list (element type retained so BYTE-typed tags stay distinguishable). */
    public record NbtList(int elementType, List<Object> values) {
        public NbtList {
            values = List.copyOf(values);
        }
    }

    /**
     * What the disk actually held for one requested cell. {@code observedBlockData},
     * {@code observedMirrorGen} and {@code observedIntentId} are purely observed values
     * (null when absent/unreadable); the {@code *Matches} helpers compare them against
     * caller expectations without ever mutating the observation.
     */
    public record ChunkObservation(
            int chunkX,
            int chunkZ,
            int blockX,
            int blockY,
            int blockZ,
            Path mcaFile,
            boolean chunkPresent,
            boolean chunkPosMatches,
            boolean sectionProved,
            List<String> sectionViolations,
            String observedBlockData,
            Long observedMirrorGen,
            String observedIntentId,
            boolean pdcPresent,
            boolean pdcDecoded,
            String error) {

        public ChunkObservation {
            sectionViolations = List.copyOf(sectionViolations);
        }

        public boolean observedBlockMatches(String expectedBlockData) {
            return observedBlockData != null
                    && RegionMcaFileReader.blockDataMatches(expectedBlockData, observedBlockData);
        }

        public boolean observedMirrorGenMatches(long expectedMirrorGen) {
            return observedMirrorGen != null && observedMirrorGen.longValue() == expectedMirrorGen;
        }

        public boolean observedIntentMatches(String expectedIntentId) {
            return expectedIntentId != null && expectedIntentId.equals(observedIntentId);
        }

        /** Live-disk block proof: chunk present, position exact, section Y unique, block equal. */
        public boolean liveBlockProved(String expectedBlockData) {
            return chunkPresent && chunkPosMatches && sectionProved
                    && observedBlockMatches(expectedBlockData);
        }

        /** The contract-I three points: live block plus decoded PDC mirror gen/intent equality. */
        public boolean threePointsProved(
                long expectedMirrorGen, String expectedIntentId, String expectedBlockData) {
            return pdcDecoded
                    && liveBlockProved(expectedBlockData)
                    && observedMirrorGenMatches(expectedMirrorGen)
                    && observedIntentMatches(expectedIntentId);
        }
    }

    /** Verification outcome: proved only when every required observed point matched. */
    public record Verification(ChunkObservation observation, boolean proved, List<String> violations) {
        public Verification {
            Objects.requireNonNull(observation, "observation");
            violations = List.copyOf(violations);
            if (proved && !violations.isEmpty()) {
                throw new IllegalArgumentException("proved verification must carry no violations");
            }
            if (!proved && violations.isEmpty()) {
                throw new IllegalArgumentException("failed verification must explain itself");
            }
        }
    }

    /**
     * Whole-world custom-marker scan outcome (B-233b BASELINE-INIT-EMPTY):
     * {@code readable} is false when any region file/chunk was corrupt,
     * truncated or over-budget (violations then explain why); {@code chunkCount}
     * counts present chunks that parsed successfully; {@code markerCount} counts
     * every compound key starting {@code fugu_blocks:} found in parsed chunks.
     * A missing region directory is a readable empty scan (0/0), never a failure.
     */
    public record CustomMarkerScan(
            boolean readable, int chunkCount, int markerCount, List<String> violations, String error) {
        public CustomMarkerScan {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    // ------------------------------------------------------------------ paths

    /** Canonical region file for a chunk: {@code <worldFolder>/region/r.<rx>.<rz>.mca}. */
    public static Path regionFile(Path worldFolder, int chunkX, int chunkZ) {
        Objects.requireNonNull(worldFolder, "worldFolder");
        int regionX = Math.floorDiv(chunkX, 32);
        int regionZ = Math.floorDiv(chunkZ, 32);
        return worldFolder.resolve("region").resolve("r." + regionX + "." + regionZ + ".mca");
    }

    /**
     * Resolves the region file under a world folder, falling back to a one-level scan of
     * immediate subdirectories (dimension layouts) when the canonical path does not exist.
     * Returns the canonical path when nothing exists (the read then fails closed as absent).
     */
    public static Path resolveRegionFile(Path worldFolder, int chunkX, int chunkZ) {
        Path canonical = regionFile(worldFolder, chunkX, chunkZ);
        if (Files.isRegularFile(canonical)) {
            return canonical;
        }
        try (var stream = Files.list(worldFolder)) {
            List<Path> dirs = stream.filter(Files::isDirectory).sorted(Comparator.naturalOrder()).toList();
            for (Path dir : dirs) {
                Path candidate = regionFile(dir, chunkX, chunkZ);
                if (Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall through to the canonical path; the ensuing read fails closed.
        }
        return canonical;
    }

    // ------------------------------------------------------------------ entry points

    /** Observes one cell from the resolved region file. Never throws for I/O/format problems. */
    public static ChunkObservation observe(Path worldFolder, WorldCell cell) {
        Objects.requireNonNull(worldFolder, "worldFolder");
        Objects.requireNonNull(cell, "cell");
        Path file = resolveRegionFile(worldFolder, cell.chunkX(), cell.chunkZ());
        return observeFile(file, cell);
    }

    /** Observes one cell from an explicit {@code .mca} file. Never throws for I/O/format problems. */
    public static ChunkObservation observeFile(Path mcaFile, WorldCell cell) {
        Objects.requireNonNull(mcaFile, "mcaFile");
        Objects.requireNonNull(cell, "cell");
        try {
            return readChunk(mcaFile, cell);
        } catch (McaReadException | RuntimeException ex) {
            String message = ex.getMessage() == null ? ex.toString() : ex.getMessage();
            return new ChunkObservation(cell.chunkX(), cell.chunkZ(), cell.x(), cell.y(), cell.z(),
                    mcaFile, false, false, false, List.of("unreadable .mca: " + message),
                    null, null, null, false, false, message);
        }
    }

    /**
     * Scans every region {@code *.mca} file under {@code worldFolder} (sorted) and every
     * present chunk location entry, reusing the same bounded decompression/NBT parser as
     * {@link #readChunk}. Any compound key starting {@code fugu_blocks:} anywhere in a
     * parsed chunk counts as a custom marker. Corrupt, truncated or over-budget files make
     * the scan unreadable with violations; a missing region directory is a readable empty
     * scan. Never throws for I/O or format problems (only for a null argument).
     */
    public static CustomMarkerScan scanCustomMarkers(Path worldFolder) {
        Objects.requireNonNull(worldFolder, "worldFolder");
        List<String> violations = new ArrayList<>();
        boolean readable = true;
        int chunkCount = 0;
        int markerCount = 0;
        List<Path> regionDirs;
        try {
            regionDirs = regionDirectoryCandidates(worldFolder);
        } catch (IOException | RuntimeException ex) {
            addScanViolation(violations, "unreadable world folder: " + worldFolder + ": " + ex.getMessage());
            return new CustomMarkerScan(false, 0, 0, violations,
                    "unreadable world folder: " + ex.getMessage());
        }
        for (Path regionDir : regionDirs) {
            if (Files.isSymbolicLink(regionDir)) {
                readable = false;
                addScanViolation(violations, "region directory is a symlink: " + regionDir);
                continue;
            }
            if (!Files.exists(regionDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            if (!Files.isDirectory(regionDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                readable = false;
                addScanViolation(violations, "region path is not a directory: " + regionDir);
                continue;
            }
            List<Path> regionFiles;
            try (var stream = Files.list(regionDir)) {
                regionFiles = stream
                        .filter(p -> p.getFileName() != null && p.getFileName().toString().endsWith(".mca"))
                        .sorted(Comparator.naturalOrder())
                        .toList();
            } catch (IOException | RuntimeException ex) {
                readable = false;
                addScanViolation(violations,
                        "unreadable region directory: " + regionDir + ": " + ex.getMessage());
                continue;
            }
            for (Path regionFile : regionFiles) {
                RegionScan scan = scanRegionFile(regionFile, violations);
                chunkCount += scan.chunkCount();
                markerCount += scan.markerCount();
                if (!scan.readable()) {
                    readable = false;
                }
            }
        }
        String error = readable ? null
                : (violations.isEmpty() ? "custom marker scan unreadable" : violations.get(0));
        return new CustomMarkerScan(readable, chunkCount, markerCount, violations, error);
    }

    private record RegionScan(boolean readable, int chunkCount, int markerCount) {}

    private static final int MAX_SCAN_VIOLATIONS = 128;

    private static void addScanViolation(List<String> violations, String violation) {
        if (violations.size() < MAX_SCAN_VIOLATIONS) {
            violations.add(violation);
        }
    }

    /**
     * Candidate region directories: the canonical {@code <world>/region}, each immediate
     * subdirectory's {@code region} (dimension layouts, mirroring
     * {@link #resolveRegionFile}), and {@code dimensions/<ns>/<dim>/region} when the passed
     * folder is a level root. Deduplicated, in deterministic order; missing candidates are
     * filtered by the caller (a missing region directory is a readable empty scan).
     */
    private static List<Path> regionDirectoryCandidates(Path worldFolder) throws IOException {
        java.util.LinkedHashSet<Path> candidates = new java.util.LinkedHashSet<>();
        candidates.add(worldFolder.resolve("region"));
        if (!Files.isDirectory(worldFolder, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(worldFolder)) {
            return List.copyOf(candidates);
        }
        try (var stream = Files.list(worldFolder)) {
            for (Path sub : stream.sorted(Comparator.naturalOrder()).toList()) {
                if (Files.isDirectory(sub, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(sub)) {
                    candidates.add(sub.resolve("region"));
                }
            }
        }
        Path dimensions = worldFolder.resolve("dimensions");
        if (Files.isDirectory(dimensions, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(dimensions)) {
            try (var namespaces = Files.list(dimensions)) {
                for (Path namespace : namespaces.sorted(Comparator.naturalOrder()).toList()) {
                    if (!Files.isDirectory(namespace, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            || Files.isSymbolicLink(namespace)) {
                        continue;
                    }
                    try (var dims = Files.list(namespace)) {
                        for (Path dim : dims.sorted(Comparator.naturalOrder()).toList()) {
                            if (Files.isDirectory(dim, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                    && !Files.isSymbolicLink(dim)) {
                                candidates.add(dim.resolve("region"));
                            }
                        }
                    }
                }
            }
        }
        return List.copyOf(candidates);
    }

    private static RegionScan scanRegionFile(Path regionFile, List<String> violations) {
        boolean readable = true;
        int chunkCount = 0;
        int markerCount = 0;
        if (Files.isSymbolicLink(regionFile)
                || !Files.isRegularFile(regionFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            addScanViolation(violations, "region file is not a regular non-symlink file: " + regionFile);
            return new RegionScan(false, 0, 0);
        }
        try (RandomAccessFile raf = new RandomAccessFile(regionFile.toFile(), "r")) {
            long fileLength = raf.length();
            if (fileLength < REGION_HEADER_BYTES) {
                addScanViolation(violations,
                        "region file shorter than 8192-byte header: " + regionFile + " size=" + fileLength);
                return new RegionScan(false, 0, 0);
            }
            for (int index = 0; index < 1024; index++) {
                raf.seek(index * 4L);
                int offsetSectors = (raf.readUnsignedByte() << 16)
                        | (raf.readUnsignedByte() << 8)
                        | raf.readUnsignedByte();
                int sectorCount = raf.readUnsignedByte();
                if (offsetSectors == 0 && sectorCount == 0) {
                    continue;
                }
                if (offsetSectors < 2 || sectorCount < 1) {
                    readable = false;
                    addScanViolation(violations, "invalid location entry in " + regionFile
                            + " index=" + index + " offset=" + offsetSectors + " sectors=" + sectorCount);
                    continue;
                }
                long sectorByteOffset = offsetSectors * 4096L;
                long sectorByteLength = sectorCount * 4096L;
                if (sectorByteOffset + sectorByteLength > fileLength) {
                    readable = false;
                    addScanViolation(violations,
                            "chunk sector extends beyond region file: " + regionFile + " index=" + index);
                    continue;
                }
                try {
                    raf.seek(sectorByteOffset);
                    int length = raf.readInt();
                    if (length < 1 || length - 1 > MAX_COMPRESSED_BYTES) {
                        throw new McaReadException("chunk compressed length out of budget: " + length);
                    }
                    if (4L + length > sectorByteLength) {
                        throw new McaReadException("chunk length exceeds its sector allocation");
                    }
                    int compression = raf.readUnsignedByte();
                    byte[] compressed = new byte[length - 1];
                    raf.readFully(compressed);
                    byte[] decompressed;
                    try {
                        decompressed = decompressBounded(compression, compressed);
                    } catch (IOException ex) {
                        throw new McaReadException("chunk decompression failed: " + ex.getMessage(), ex);
                    }
                    Map<String, Object> root = parseChunkNbt(decompressed);
                    chunkCount++;
                    List<String> foundKeys = new ArrayList<>();
                    collectCustomMarkerKeys(root, foundKeys, 0);
                    markerCount += foundKeys.size();
                    for (String key : foundKeys) {
                        addScanViolation(violations,
                                "custom-marker:" + regionFile.getFileName() + "#" + index + ":" + key);
                    }
                } catch (IOException | RuntimeException ex) {
                    readable = false;
                    String message = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    addScanViolation(violations,
                            "unreadable chunk in " + regionFile + " index=" + index + ": " + message);
                }
            }
        } catch (IOException | RuntimeException ex) {
            addScanViolation(violations, "region file unreadable: " + regionFile + ": " + ex.getMessage());
            return new RegionScan(false, chunkCount, markerCount);
        }
        return new RegionScan(readable, chunkCount, markerCount);
    }

    @SuppressWarnings("unchecked")
    private static void collectCustomMarkerKeys(Object node, List<String> foundKeys, int depth) {
        if (node == null || depth > MAX_NESTING_DEPTH) {
            return;
        }
        if (node instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) node;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getKey().startsWith("fugu_blocks:")) {
                    foundKeys.add(entry.getKey());
                }
                collectCustomMarkerKeys(entry.getValue(), foundKeys, depth + 1);
            }
        } else if (node instanceof NbtList list) {
            for (Object element : list.values()) {
                collectCustomMarkerKeys(element, foundKeys, depth + 1);
            }
        }
    }

    /**
     * Strict single-chunk read (used by {@link #observeFile} and verification tests):
     * throws {@link McaReadException} on any format/budget problem instead of returning a
     * half-proved observation.
     */
    public static ChunkObservation readChunk(Path mcaFile, WorldCell cell) throws McaReadException {
        Objects.requireNonNull(mcaFile, "mcaFile");
        Objects.requireNonNull(cell, "cell");
        if (!Files.isRegularFile(mcaFile)) {
            throw new McaReadException("region file absent: " + mcaFile);
        }
        try (RandomAccessFile raf = new RandomAccessFile(mcaFile.toFile(), "r")) {
            long fileLength = raf.length();
            if (fileLength < REGION_HEADER_BYTES) {
                throw new McaReadException("region file shorter than 8192-byte header: " + fileLength);
            }
            int index = Math.floorMod(cell.chunkX(), 32) + 32 * Math.floorMod(cell.chunkZ(), 32);
            raf.seek(index * 4L);
            int offsetSectors = (raf.readUnsignedByte() << 16)
                    | (raf.readUnsignedByte() << 8)
                    | raf.readUnsignedByte();
            int sectorCount = raf.readUnsignedByte();
            if (offsetSectors == 0 && sectorCount == 0) {
                return new ChunkObservation(cell.chunkX(), cell.chunkZ(), cell.x(), cell.y(), cell.z(),
                        mcaFile, false, false, false,
                        List.of("chunk absent from region header (zero location entry)"),
                        null, null, null, false, false, "chunk absent");
            }
            if (offsetSectors < 2 || sectorCount < 1) {
                throw new McaReadException("invalid location entry offset=" + offsetSectors
                        + " sectors=" + sectorCount);
            }
            long sectorByteOffset = offsetSectors * 4096L;
            long sectorByteLength = sectorCount * 4096L;
            if (sectorByteOffset + sectorByteLength > fileLength) {
                throw new McaReadException("chunk sector extends beyond region file");
            }
            raf.seek(sectorByteOffset);
            int length = raf.readInt();
            if (length < 1 || length - 1 > MAX_COMPRESSED_BYTES) {
                throw new McaReadException("chunk compressed length out of budget: " + length);
            }
            if (4L + length > sectorByteLength) {
                throw new McaReadException("chunk length exceeds its sector allocation");
            }
            int compression = raf.readUnsignedByte();
            byte[] compressed = new byte[length - 1];
            raf.readFully(compressed);
            byte[] decompressed;
            try {
                decompressed = decompressBounded(compression, compressed);
            } catch (IOException ex) {
                throw new McaReadException("chunk decompression failed: " + ex.getMessage(), ex);
            }
            Map<String, Object> root = parseChunkNbt(decompressed);
            return extractObservation(mcaFile, cell, root);
        } catch (McaReadException ex) {
            throw ex;
        } catch (EOFException ex) {
            throw new McaReadException("truncated region file", ex);
        } catch (IOException ex) {
            throw new McaReadException("region file unreadable: " + ex.getMessage(), ex);
        }
    }

    /** Contract-I verification: observed block + PDC mirror/intent must all match expectations. */
    public static Verification verifySuccessAfterImage(
            Path worldFolder, WorldCell cell, long expectedMirrorGen, String expectedIntentId,
            String expectedBlockData) {
        ChunkObservation observation = observe(worldFolder, cell);
        return verifySuccessAfterImage(observation, expectedMirrorGen, expectedIntentId,
                expectedBlockData);
    }

    /** Contract-I verification against an already-read observation. */
    public static Verification verifySuccessAfterImage(
            ChunkObservation observation, long expectedMirrorGen, String expectedIntentId,
            String expectedBlockData) {
        List<String> violations = new ArrayList<>();
        collectBaseViolations(observation, violations);
        if (!observation.observedBlockMatches(expectedBlockData)) {
            violations.add("observed block does not match expected after-image: observed="
                    + observation.observedBlockData() + " expected=" + expectedBlockData);
        }
        if (!observation.pdcPresent()) {
            violations.add("chunk PDC mirror absent (no fugu_blocks markers on disk)");
        } else if (!observation.pdcDecoded()) {
            violations.add("chunk PDC mirror undecodable: " + observation.error());
        }
        if (!observation.observedMirrorGenMatches(expectedMirrorGen)) {
            violations.add("observed mirror_gen does not match: observed="
                    + observation.observedMirrorGen() + " expected=" + expectedMirrorGen);
        }
        if (!observation.observedIntentMatches(expectedIntentId)) {
            violations.add("observed intent_id does not match: observed="
                    + observation.observedIntentId() + " expected=" + expectedIntentId);
        }
        boolean proved = observation.threePointsProved(expectedMirrorGen, expectedIntentId,
                expectedBlockData);
        return new Verification(observation, proved, proved ? List.of() : violations);
    }

    /**
     * Live-disk block verification (pulse START/EXTEND phases): the saved block itself must
     * match, with unique section tagging; no PDC mirror claim is made or demanded.
     */
    public static Verification verifyLiveBlock(
            Path worldFolder, WorldCell cell, String expectedBlockData) {
        ChunkObservation observation = observe(worldFolder, cell);
        List<String> violations = new ArrayList<>();
        collectBaseViolations(observation, violations);
        if (!observation.observedBlockMatches(expectedBlockData)) {
            violations.add("observed block does not match expected live block: observed="
                    + observation.observedBlockData() + " expected=" + expectedBlockData);
        }
        boolean proved = observation.liveBlockProved(expectedBlockData);
        return new Verification(observation, proved, proved ? List.of() : violations);
    }

    /** Contract-II unmanaged verification: expected block present and every PDC marker absent. */
    public static Verification verifyNoEffectUnmanaged(
            Path worldFolder, WorldCell cell, String expectedBlockData) {
        ChunkObservation observation = observe(worldFolder, cell);
        List<String> violations = new ArrayList<>();
        collectBaseViolations(observation, violations);
        if (!observation.observedBlockMatches(expectedBlockData)) {
            violations.add("observed block does not match expected pre-image: observed="
                    + observation.observedBlockData() + " expected=" + expectedBlockData);
        }
        if (observation.pdcPresent()) {
            violations.add("unmanaged chunk must carry no fugu_blocks PDC markers on disk");
        }
        boolean proved = observation.liveBlockProved(expectedBlockData) && !observation.pdcPresent();
        return new Verification(observation, proved, proved ? List.of() : violations);
    }

    /** Contract-II managed verification: previous mirror/intent fixed, expected pre-image block. */
    public static Verification verifyNoEffectManaged(
            Path worldFolder, WorldCell cell, long existingMirrorGen, String existingIntentId,
            String expectedBlockData) {
        ChunkObservation observation = observe(worldFolder, cell);
        return verifySuccessAfterImage(observation, existingMirrorGen, existingIntentId,
                expectedBlockData);
    }

    private static void collectBaseViolations(ChunkObservation observation, List<String> violations) {
        if (!observation.chunkPresent()) {
            violations.add("chunk not present on disk"
                    + (observation.error() == null ? "" : ": " + observation.error()));
        }
        if (observation.chunkPresent() && !observation.chunkPosMatches()) {
            violations.add("chunk xPos/zPos do not match requested chunk "
                    + observation.chunkX() + "," + observation.chunkZ());
        }
        if (observation.chunkPresent() && !observation.sectionProved()) {
            violations.addAll(observation.sectionViolations());
        }
        if (observation.chunkPresent() && observation.sectionViolations().isEmpty()
                && !observation.sectionProved()) {
            violations.add("section Y tag not uniquely proved");
        }
    }

    // ------------------------------------------------------------------ block-data equality

    /**
     * Order-insensitive BlockData equality over {@code name[prop=value,...]} strings
     * (Bukkit property order is not a stable contract); plain names compare directly.
     */
    public static boolean blockDataMatches(String expected, String observed) {
        if (expected == null || observed == null) {
            return false;
        }
        ParsedBlockData left = parseBlockData(expected.trim());
        ParsedBlockData right = parseBlockData(observed.trim());
        if (left == null || right == null) {
            return expected.trim().equals(observed.trim());
        }
        return left.name().equals(right.name()) && left.properties().equals(right.properties());
    }

    private record ParsedBlockData(String name, Map<String, String> properties) {}

    private static ParsedBlockData parseBlockData(String text) {
        int open = text.indexOf('[');
        if (open < 0) {
            if (text.contains("]") || text.isBlank()) {
                return null;
            }
            return new ParsedBlockData(text, Map.of());
        }
        if (!text.endsWith("]")) {
            return null;
        }
        String name = text.substring(0, open);
        String inside = text.substring(open + 1, text.length() - 1);
        Map<String, String> props = new LinkedHashMap<>();
        if (!inside.isBlank()) {
            for (String pair : inside.split(",", -1)) {
                int eq = pair.indexOf('=');
                if (eq <= 0) {
                    return null;
                }
                props.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
            }
        }
        return new ParsedBlockData(name, Map.copyOf(props));
    }

    // ------------------------------------------------------------------ decompression

    private static byte[] decompressBounded(int compression, byte[] compressed) throws IOException {
        InputStream raw = new ByteArrayInputStream(compressed);
        InputStream in = switch (compression) {
            case 1 -> new GZIPInputStream(raw);
            case 2 -> new InflaterInputStream(raw);
            case 3 -> raw;
            default -> throw new McaReadException("unsupported compression type " + compression
                    + " (lz4 chunks are not accepted)");
        };
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(compressed.length, 8192));
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_DECOMPRESSED_BYTES) {
                    throw new McaReadException("decompressed chunk exceeds " + MAX_DECOMPRESSED_BYTES + " B");
                }
                out.write(buffer, 0, read);
            }
            if (total == 0) {
                throw new McaReadException("decompressed chunk is empty");
            }
            return out.toByteArray();
        } catch (ZipException ex) {
            throw new McaReadException("corrupt compressed chunk: " + ex.getMessage(), ex);
        }
    }

    // ------------------------------------------------------------------ NBT extraction

    @SuppressWarnings("unchecked")
    private static ChunkObservation extractObservation(
            Path mcaFile, WorldCell cell, Map<String, Object> root) throws McaReadException {
        // Chunk position (xPos/zPos): absent or mismatched position can never prove anything.
        boolean posMatches = false;
        Object xObj = root.get("xPos");
        Object zObj = root.get("zPos");
        if (xObj instanceof Number x && zObj instanceof Number z) {
            posMatches = x.intValue() == cell.chunkX() && z.intValue() == cell.chunkZ();
        }

        List<String> sectionViolations = new ArrayList<>();
        List<McaSectionVerifier.TagObservation> tagObservations = new ArrayList<>();
        Map<String, Object> targetSection = null;
        int targetMatches = 0;
        Object sectionsObj = root.get("sections");
        if (!(sectionsObj instanceof NbtList sections)) {
            sectionViolations.add("chunk NBT has no sections list");
        } else {
            int expectedY = McaSectionVerifier.sectionYForBlockY(cell.y());
            for (Object element : sections.values()) {
                if (!(element instanceof Map)) {
                    sectionViolations.add("section entry is not a compound");
                    continue;
                }
                Map<String, Object> section = (Map<String, Object>) element;
                Object yObj = section.get("Y");
                if (yObj instanceof Byte yByte) {
                    tagObservations.add(new McaSectionVerifier.TagObservation(yByte.intValue(), true));
                    if (yByte.intValue() == expectedY) {
                        targetMatches++;
                        targetSection = section;
                    }
                } else if (yObj instanceof Number yNum) {
                    tagObservations.add(new McaSectionVerifier.TagObservation(yNum.intValue(), false));
                    if (yNum.intValue() == expectedY) {
                        targetMatches++;
                        targetSection = section;
                    }
                } else {
                    sectionViolations.add("section missing BYTE Y tag");
                }
            }
            McaSectionVerifier.SectionVerification sectionCheck =
                    McaSectionVerifier.verifyUniqueSectionTag(tagObservations, cell.y());
            sectionViolations.addAll(sectionCheck.violations());
        }
        boolean sectionProved = sectionViolations.isEmpty() && targetMatches == 1 && targetSection != null;

        String observedBlock = null;
        if (sectionProved) {
            observedBlock = decodeBlockAt(targetSection, cell, sectionViolations);
            if (observedBlock == null && sectionViolations.isEmpty()) {
                sectionViolations.add("block_states decode produced no block");
            }
            sectionProved = sectionViolations.isEmpty();
        }

        PdcObservation pdc = extractPdc(root, cell);
        String error = pdc.error();
        return new ChunkObservation(
                cell.chunkX(), cell.chunkZ(), cell.x(), cell.y(), cell.z(), mcaFile,
                true, posMatches, sectionProved, sectionViolations, observedBlock,
                pdc.observedMirrorGen(), pdc.observedIntentId(), pdc.present(), pdc.decoded(),
                error);
    }

    @SuppressWarnings("unchecked")
    private static String decodeBlockAt(
            Map<String, Object> section, WorldCell cell, List<String> violations) {
        Object statesObj = section.get("block_states");
        if (!(statesObj instanceof Map)) {
            violations.add("section has no block_states compound");
            return null;
        }
        Map<String, Object> states = (Map<String, Object>) statesObj;
        Object paletteObj = states.get("palette");
        if (!(paletteObj instanceof NbtList palette) || palette.values().isEmpty()) {
            violations.add("block_states palette missing or empty");
            return null;
        }
        int paletteIndex = 0;
        Object dataObj = states.get("data");
        if (dataObj != null) {
            if (!(dataObj instanceof long[] data)) {
                violations.add("block_states data is not a long array");
                return null;
            }
            int bits = bitsForPalette(palette.values().size());
            int localIndex = (McaSectionVerifier.localY(cell.y()) << 8)
                    + (cell.localZ() << 4) + cell.localX();
            int entriesPerLong = 64 / bits;
            long longIndex = localIndex / (long) entriesPerLong;
            int shift = (localIndex % entriesPerLong) * bits;
            if (longIndex < 0 || longIndex >= data.length) {
                violations.add("block_states data too short for local index " + localIndex);
                return null;
            }
            long mask = bits == 64 ? -1L : (1L << bits) - 1L;
            paletteIndex = (int) ((data[(int) longIndex] >>> shift) & mask);
        }
        if (paletteIndex < 0 || paletteIndex >= palette.values().size()) {
            violations.add("palette index out of range: " + paletteIndex);
            return null;
        }
        Object entryObj = palette.values().get(paletteIndex);
        if (!(entryObj instanceof Map)) {
            violations.add("palette entry is not a compound");
            return null;
        }
        Map<String, Object> entry = (Map<String, Object>) entryObj;
        Object nameObj = entry.get("Name");
        if (!(nameObj instanceof String name) || name.isBlank()) {
            violations.add("palette entry has no Name");
            return null;
        }
        Object propsObj = entry.get("Properties");
        if (propsObj == null) {
            return name;
        }
        if (!(propsObj instanceof Map)) {
            violations.add("palette Properties is not a compound");
            return null;
        }
        Map<String, Object> props = (Map<String, Object>) propsObj;
        Map<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> prop : props.entrySet()) {
            sorted.put(prop.getKey(), String.valueOf(prop.getValue()));
        }
        StringBuilder sb = new StringBuilder(name).append('[');
        boolean first = true;
        for (Map.Entry<String, String> prop : sorted.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            sb.append(prop.getKey()).append('=').append(prop.getValue());
            first = false;
        }
        return sb.append(']').toString();
    }

    /** Minecraft block-states packing: max(4, ceil(log2(paletteSize))) bits per entry. */
    static int bitsForPalette(int paletteSize) {
        if (paletteSize <= 1) {
            return 4;
        }
        return Math.max(4, 32 - Integer.numberOfLeadingZeros(paletteSize - 1));
    }

    // ------------------------------------------------------------------ chunk PDC mirror

    private record PdcObservation(
            boolean present, boolean decoded, Long observedMirrorGen, String observedIntentId,
            String error) {}

    private static PdcObservation extractPdc(Map<String, Object> root, WorldCell cell) {
        Map<String, Object> found = new LinkedHashMap<>();
        List<String> conflicts = new ArrayList<>();
        collectPdcEntries(root, found, conflicts, 0);
        if (!conflicts.isEmpty()) {
            return new PdcObservation(true, false, null, null, String.join("; ", conflicts));
        }
        if (found.isEmpty()) {
            return new PdcObservation(false, false, null, null, null);
        }
        Long chunkGen = null;
        Object genObj = found.get(ChunkPdcCodec.KEY_CHUNK_GEN);
        if (genObj instanceof Number num) {
            chunkGen = num.longValue();
        } else if (genObj instanceof String text) {
            try {
                chunkGen = Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                chunkGen = null;
            }
        }
        Object indexObj = found.get(ChunkPdcCodec.KEY_PALETTE_V1);
        String indexJson = indexObj instanceof String s ? s : null;

        Map<Integer, byte[]> partsByIndex = new TreeMap<>();
        String partError = null;
        for (Map.Entry<String, Object> entry : found.entrySet()) {
            if (!entry.getKey().startsWith(ChunkPdcCodec.KEY_PART_PREFIX)) {
                continue;
            }
            String suffix = entry.getKey().substring(ChunkPdcCodec.KEY_PART_PREFIX.length());
            try {
                int partIndex = Integer.parseInt(suffix);
                if (entry.getValue() instanceof byte[] bytes) {
                    partsByIndex.put(partIndex, bytes);
                } else {
                    partError = "palette part " + partIndex + " is not a BYTE_ARRAY";
                }
            } catch (NumberFormatException ex) {
                partError = "malformed palette part key: " + entry.getKey();
            }
        }
        if (indexJson == null) {
            return new PdcObservation(true, false, chunkGen, null,
                    "chunk PDC index missing or not a STRING");
        }
        ChunkPdcCodec.ChunkPaletteIndex index;
        try {
            index = ChunkPdcCodec.parseIndexJson(indexJson);
        } catch (RuntimeException ex) {
            return new PdcObservation(true, false, chunkGen, null,
                    "chunk PDC index undecodable: " + ex.getMessage());
        }
        Long observedMirror = chunkGen != null ? chunkGen : index.mirrorGen();
        // P2-5: the decoded PDC index must belong to the requested chunk. Its
        // chunkX/chunkZ (and worldUuid, always present in the strict index) are
        // verified against the requested cell here; a mirror/intent harvested
        // from another chunk's index must never prove this chunk, however well
        // the payload decodes. Fail closed as undecodable for this request.
        if (index.chunkX() != cell.chunkX() || index.chunkZ() != cell.chunkZ()
                || !index.worldUuid().equals(cell.worldUuid())) {
            return new PdcObservation(true, false, observedMirror, index.intentId(),
                    "chunk PDC index coordinates mismatch: index worldUuid="
                            + index.worldUuid() + " chunk=(" + index.chunkX() + ","
                            + index.chunkZ() + ") requested worldUuid=" + cell.worldUuid()
                            + " chunk=(" + cell.chunkX() + "," + cell.chunkZ() + ")");
        }
        if (partError != null) {
            return new PdcObservation(true, false, observedMirror, index.intentId(), partError);
        }
        // Surplus/missing parts are a decode failure before Codec.decode sees the payload.
        if (partsByIndex.size() != index.partCount()
                || !partsByIndex.keySet().equals(expectedPartKeys(index.partCount()))) {
            return new PdcObservation(true, false, observedMirror, index.intentId(),
                    "chunk PDC parts mismatch: index partCount=" + index.partCount()
                            + " observed parts=" + partsByIndex.keySet());
        }
        if (chunkGen == null) {
            return new PdcObservation(true, false, observedMirror, index.intentId(),
                    "chunk_gen missing or not numeric");
        }
        List<byte[]> orderedParts = new ArrayList<>(index.partCount());
        for (int i = 0; i < index.partCount(); i++) {
            orderedParts.add(partsByIndex.get(i));
        }
        try {
            ChunkPdcCodec.decode(chunkGen.longValue(), indexJson, orderedParts);
        } catch (RuntimeException ex) {
            return new PdcObservation(true, false, observedMirror, index.intentId(),
                    "chunk PDC decode failed: " + ex.getMessage());
        }
        return new PdcObservation(true, true, observedMirror, index.intentId(), null);
    }

    private static java.util.Set<Integer> expectedPartKeys(int partCount) {
        java.util.Set<Integer> keys = new java.util.LinkedHashSet<>();
        for (int i = 0; i < partCount; i++) {
            keys.add(i);
        }
        return keys;
    }

    @SuppressWarnings("unchecked")
    private static void collectPdcEntries(
            Object node, Map<String, Object> found, List<String> conflicts, int depth) {
        if (depth > MAX_NESTING_DEPTH || node == null) {
            return;
        }
        if (node instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) node;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                String key = entry.getKey();
                Object value = unwrapPdcValue(entry.getValue());
                if (isPdcKey(key)) {
                    Object previous = found.get(key);
                    if (previous == null) {
                        found.put(key, value);
                    } else if (!pdcValuesEqual(previous, value)) {
                        conflicts.add("conflicting chunk PDC values for key " + key);
                    }
                }
                collectPdcEntries(entry.getValue(), found, conflicts, depth + 1);
            }
        } else if (node instanceof NbtList list) {
            for (Object element : list.values()) {
                collectPdcEntries(element, found, conflicts, depth + 1);
            }
        }
    }

    private static boolean isPdcKey(String key) {
        return ChunkPdcCodec.KEY_CHUNK_GEN.equals(key)
                || ChunkPdcCodec.KEY_PALETTE_V1.equals(key)
                || key.startsWith(ChunkPdcCodec.KEY_PART_PREFIX);
    }

    /**
     * Paper may wrap simple PDC values one level deep in some serialisations; a compound
     * carrying a single {@code value} entry is unwrapped, anything else is kept as-is
     * (and will fail the strict type checks in {@link #extractPdc} rather than guess).
     */
    @SuppressWarnings("unchecked")
    private static Object unwrapPdcValue(Object value) {
        if (value instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) value;
            if (map.size() == 1 && map.containsKey("value")) {
                return map.get("value");
            }
        }
        return value;
    }

    private static boolean pdcValuesEqual(Object left, Object right) {
        if (left instanceof byte[] lb && right instanceof byte[] rb) {
            return Arrays.equals(lb, rb);
        }
        return Objects.equals(left, right);
    }

    // ------------------------------------------------------------------ NBT parser

    private static Map<String, Object> parseChunkNbt(byte[] data) throws McaReadException {
        NbtParser parser = new NbtParser(data);
        Map<String, Object> root = parser.parseDocument();
        return root;
    }

    private static final class NbtParser {
        private final byte[] data;
        private int pos;
        private int tagCount;

        private NbtParser(byte[] data) {
            this.data = data;
        }

        private Map<String, Object> parseDocument() throws McaReadException {
            if (data.length == 0) {
                throw new McaReadException("empty chunk NBT");
            }
            int rootType = readU8();
            if (rootType != 10) {
                throw new McaReadException("chunk root tag is not a compound: " + rootType);
            }
            readString();
            Map<String, Object> root = parseCompound(1);
            if (pos != data.length) {
                throw new McaReadException("trailing bytes after chunk root compound: "
                        + (data.length - pos));
            }
            return root;
        }

        private Object parsePayload(int type, int depth) throws McaReadException {
            if (++tagCount > MAX_TAG_COUNT) {
                throw new McaReadException("NBT tag count exceeds " + MAX_TAG_COUNT);
            }
            if (depth > MAX_NESTING_DEPTH) {
                throw new McaReadException("NBT nesting exceeds " + MAX_NESTING_DEPTH);
            }
            return switch (type) {
                case 1 -> (byte) readU8();
                case 2 -> (short) readI16();
                case 3 -> readI32();
                case 4 -> readI64();
                case 5 -> Float.intBitsToFloat(readI32());
                case 6 -> Double.longBitsToDouble(readI64());
                case 7 -> parseByteArray();
                case 8 -> readString();
                case 9 -> parseList(depth);
                case 10 -> parseCompound(depth);
                case 11 -> parseIntArray();
                case 12 -> parseLongArray();
                default -> throw new McaReadException("unknown NBT tag type " + type);
            };
        }

        private Map<String, Object> parseCompound(int depth) throws McaReadException {
            Map<String, Object> map = new LinkedHashMap<>();
            while (true) {
                int type = readU8();
                if (type == 0) {
                    return map;
                }
                if (type < 1 || type > 12) {
                    throw new McaReadException("unknown NBT tag type " + type);
                }
                String name = readString();
                map.put(name, parsePayload(type, depth + 1));
            }
        }

        private NbtList parseList(int depth) throws McaReadException {
            int elementType = readU8();
            int length = readI32();
            if (length < 0 || length > MAX_ARRAY_LENGTH) {
                throw new McaReadException("list length out of budget: " + length);
            }
            if (elementType < 0 || elementType > 12) {
                throw new McaReadException("unknown list element type " + elementType);
            }
            if (length > 0 && elementType == 0) {
                throw new McaReadException("non-empty list with END element type");
            }
            List<Object> values = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                values.add(parsePayload(elementType, depth + 1));
            }
            return new NbtList(elementType, values);
        }

        private byte[] parseByteArray() throws McaReadException {
            int length = readI32();
            if (length < 0 || length > MAX_ARRAY_LENGTH) {
                throw new McaReadException("byte-array length out of budget: " + length);
            }
            requireRemaining(length);
            byte[] value = Arrays.copyOfRange(data, pos, pos + length);
            pos += length;
            return value;
        }

        private int[] parseIntArray() throws McaReadException {
            int length = readI32();
            if (length < 0 || length > MAX_ARRAY_LENGTH) {
                throw new McaReadException("int-array length out of budget: " + length);
            }
            long needed = (long) length * 4L;
            if (needed > remaining()) {
                throw new McaReadException("truncated int array");
            }
            int[] value = new int[length];
            for (int i = 0; i < length; i++) {
                value[i] = readI32();
            }
            return value;
        }

        private long[] parseLongArray() throws McaReadException {
            int length = readI32();
            if (length < 0 || length > MAX_ARRAY_LENGTH) {
                throw new McaReadException("long-array length out of budget: " + length);
            }
            long needed = (long) length * 8L;
            if (needed > remaining()) {
                throw new McaReadException("truncated long array");
            }
            long[] value = new long[length];
            for (int i = 0; i < length; i++) {
                value[i] = readI64();
            }
            return value;
        }

        private String readString() throws McaReadException {
            int length = readU16();
            requireRemaining(length);
            String value = new String(data, pos, length, StandardCharsets.UTF_8);
            pos += length;
            return value;
        }

        private int remaining() {
            return data.length - pos;
        }

        private void requireRemaining(int needed) throws McaReadException {
            if (needed < 0 || needed > remaining()) {
                throw new McaReadException("truncated NBT payload");
            }
        }

        private int readU8() throws McaReadException {
            requireRemaining(1);
            return data[pos++] & 0xFF;
        }

        private int readU16() throws McaReadException {
            requireRemaining(2);
            int value = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return value;
        }

        private int readI16() throws McaReadException {
            requireRemaining(2);
            int value = (short) (((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF));
            pos += 2;
            return value;
        }

        private int readI32() throws McaReadException {
            requireRemaining(4);
            int value = ((data[pos] & 0xFF) << 24)
                    | ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8)
                    | (data[pos + 3] & 0xFF);
            pos += 4;
            return value;
        }

        private long readI64() throws McaReadException {
            requireRemaining(8);
            long value = ((long) readI32() << 32) | (readI32() & 0xFFFF_FFFFL);
            return value;
        }
    }
}
