package dev.fugu.companion.client.map;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Properties;

/**
 * Persistent minimap settings in {@code config/fugu-companion/map.properties} (B-242c).
 *
 * <p>Exactly four minimap settings plus the minimap visibility toggle. Writes are atomic
 * (temp file in the same directory + {@code ATOMIC_MOVE}, falling back to a plain replace
 * when the filesystem does not support atomic moves) so a crash mid-write cannot leave a
 * truncated properties file behind.
 */
public final class MapClientSettings {
    private static final MapClientSettings INSTANCE = new MapClientSettings();

    public enum Shape {
        CIRCLE("丸"),
        SQUARE("四角");

        private final String displayName;

        Shape(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        /** Alias for {@link #displayName()}. */
        public String label() {
            return displayName;
        }

        public Shape next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    public enum Rotation {
        PLAYER_FOLLOW("追従"),
        NORTH_LOCKED("北固定");

        private final String displayName;

        Rotation(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        /** Alias for {@link #displayName()}. */
        public String label() {
            return displayName;
        }

        public Rotation next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    public enum CaveMode {
        AUTO("自動"),
        SURFACE("地上");

        private final String displayName;

        CaveMode(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        /** Alias for {@link #displayName()}. */
        public String label() {
            return displayName;
        }

        public CaveMode next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    public enum ZoomLevel {
        NEAR("近", 3),
        MEDIUM("中", 5),
        FAR("遠", 8);

        private final String displayName;
        private final int chunksRadius;

        ZoomLevel(String displayName, int chunksRadius) {
            this.displayName = displayName;
            this.chunksRadius = chunksRadius;
        }

        public String displayName() {
            return displayName;
        }

        /** Alias for {@link #displayName()}. */
        public String label() {
            return displayName;
        }

        /** Chunk radius around the player (3 / 5 / 8 chunks). */
        public int chunksRadius() {
            return chunksRadius;
        }

        /** Block radius around the player ({@code chunksRadius * 16}). */
        public int blockRadius() {
            return chunksRadius * 16;
        }

        /** Alias for {@link #blockRadius()}. */
        public int blocksRadius() {
            return blockRadius();
        }

        /** Full block span covered by the minimap ({@code blockRadius * 2}). */
        public int diameterBlocks() {
            return blockRadius() * 2;
        }

        /**
         * Blocks represented by one minimap pixel when the whole zoom span is squeezed into
         * {@code pixelSize} pixels. Non-positive sizes fall back to the full block diameter.
         */
        public double blocksPerPixel(int pixelSize) {
            if (pixelSize <= 0) {
                return diameterBlocks();
            }
            return (double) diameterBlocks() / pixelSize;
        }

        public ZoomLevel next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    private Shape shape = Shape.CIRCLE;
    private Rotation rotation = Rotation.PLAYER_FOLLOW;
    private CaveMode caveMode = CaveMode.AUTO;
    private ZoomLevel zoomLevel = ZoomLevel.MEDIUM;
    private boolean minimapVisible = true;
    private Path file;
    private boolean loaded;

    public MapClientSettings() {}

    public static MapClientSettings get() {
        return INSTANCE;
    }

    public synchronized void ensureLoaded(Path gameDir) {
        if (loaded || gameDir == null) {
            return;
        }
        Path target = gameDir.resolve("config").resolve("fugu-companion").resolve("map.properties");
        loadFromFile(target);
    }

    public synchronized void loadFromFile(Path propertiesFile) {
        this.file = propertiesFile;
        this.loaded = true;
        if (propertiesFile == null) {
            return;
        }
        try {
            Path parent = propertiesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.isRegularFile(propertiesFile)) {
                writeFileAtomic();
                return;
            }
            Properties p = new Properties();
            try (Reader reader = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
                p.load(reader);
            }
            shape = parseEnum(p.getProperty("shape"), Shape.class, Shape.CIRCLE, Shape.values());
            rotation = parseEnum(
                    p.getProperty("rotation"), Rotation.class, Rotation.PLAYER_FOLLOW, Rotation.values());
            caveMode = parseEnum(p.getProperty("caveMode"), CaveMode.class, CaveMode.AUTO, CaveMode.values());
            String zoomRaw = p.getProperty("zoomLevel");
            if (zoomRaw == null) {
                zoomRaw = p.getProperty("zoom");
            }
            zoomLevel = parseEnum(zoomRaw, ZoomLevel.class, ZoomLevel.MEDIUM, ZoomLevel.values());
            minimapVisible = parseBoolean(p.getProperty("minimapVisible"), true);
        } catch (IOException ignored) {
            // Keep safe defaults on corrupt/unreadable config
        }
    }

    public synchronized Shape shape() {
        return shape;
    }

    public synchronized Rotation rotation() {
        return rotation;
    }

    public synchronized CaveMode caveMode() {
        return caveMode;
    }

    public synchronized ZoomLevel zoomLevel() {
        return zoomLevel;
    }

    /** Alias for {@link #zoomLevel()}. */
    public synchronized ZoomLevel zoom() {
        return zoomLevel;
    }

    public synchronized boolean minimapVisible() {
        return minimapVisible;
    }

    public synchronized void setShape(Shape value) {
        if (value != null && this.shape != value) {
            this.shape = value;
            save();
        }
    }

    public synchronized Shape cycleShape() {
        this.shape = this.shape.next();
        save();
        return this.shape;
    }

    public synchronized void setRotation(Rotation value) {
        if (value != null && this.rotation != value) {
            this.rotation = value;
            save();
        }
    }

    public synchronized Rotation cycleRotation() {
        this.rotation = this.rotation.next();
        save();
        return this.rotation;
    }

    public synchronized void setCaveMode(CaveMode value) {
        if (value != null && this.caveMode != value) {
            this.caveMode = value;
            save();
        }
    }

    public synchronized CaveMode cycleCaveMode() {
        this.caveMode = this.caveMode.next();
        save();
        return this.caveMode;
    }

    public synchronized void setZoomLevel(ZoomLevel value) {
        if (value != null && this.zoomLevel != value) {
            this.zoomLevel = value;
            save();
        }
    }

    /** Alias for {@link #setZoomLevel(ZoomLevel)}. */
    public synchronized void setZoom(ZoomLevel value) {
        setZoomLevel(value);
    }

    public synchronized ZoomLevel cycleZoom() {
        this.zoomLevel = this.zoomLevel.next();
        save();
        return this.zoomLevel;
    }

    /** Alias for {@link #cycleZoom()}. */
    public synchronized ZoomLevel cycleZoomLevel() {
        return cycleZoom();
    }

    public synchronized void setMinimapVisible(boolean value) {
        if (this.minimapVisible != value) {
            this.minimapVisible = value;
            save();
        }
    }

    public synchronized boolean toggleMinimapVisible() {
        this.minimapVisible = !this.minimapVisible;
        save();
        return this.minimapVisible;
    }

    public synchronized void resetToDefaults() {
        boolean changed = this.shape != Shape.CIRCLE
                || this.rotation != Rotation.PLAYER_FOLLOW
                || this.caveMode != CaveMode.AUTO
                || this.zoomLevel != ZoomLevel.MEDIUM
                || !this.minimapVisible;
        this.shape = Shape.CIRCLE;
        this.rotation = Rotation.PLAYER_FOLLOW;
        this.caveMode = CaveMode.AUTO;
        this.zoomLevel = ZoomLevel.MEDIUM;
        this.minimapVisible = true;
        if (changed) {
            save();
        }
    }

    public synchronized void flush() {
        save();
    }

    private void save() {
        if (file == null) {
            return;
        }
        try {
            writeFileAtomic();
        } catch (IOException ignored) {
            // Non-fatal persistence failure
        }
    }

    private void writeFileAtomic() throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder body = new StringBuilder();
        body.append("shape=").append(shape.name()).append('\n')
                .append("rotation=").append(rotation.name()).append('\n')
                .append("caveMode=").append(caveMode.name()).append('\n')
                .append("zoomLevel=").append(zoomLevel.name()).append('\n')
                .append("minimapVisible=").append(minimapVisible).append('\n');
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, body.toString(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean parseBoolean(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(trimmed)) {
            return true;
        }
        if ("false".equals(trimmed)) {
            return false;
        }
        return fallback;
    }

    private static <E extends Enum<E>> E parseEnum(String raw, Class<E> type, E fallback, E[] values) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        try {
            return Enum.valueOf(type, trimmed.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            // fall through to label matching
        }
        for (E value : values) {
            String label = labelOf(value);
            if (label != null && label.equals(trimmed)) {
                return value;
            }
        }
        return fallback;
    }

    private static String labelOf(Enum<?> value) {
        if (value instanceof Shape s) {
            return s.displayName();
        }
        if (value instanceof Rotation r) {
            return r.displayName();
        }
        if (value instanceof CaveMode c) {
            return c.displayName();
        }
        if (value instanceof ZoomLevel z) {
            return z.displayName();
        }
        return null;
    }
}
