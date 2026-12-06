package dev.fugu.companion.client.combat.motion;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Loads bundled motion timelines and hot-reloads overrides from
 * {@code config/fugu-companion/motions} and an optional custom {@code motionDir}.
 * Keeps the last valid clip if a modified file has syntax or validation errors.
 */
public final class MotionTimelineLibrary {
    public static final List<String> BUNDLED_CLIP_IDS =
            List.of(
                    "hunter_basic_1",
                    "hunter_basic_2",
                    "hunter_basic_3",
                    "hunter_heavy",
                    "hunter_heavy_combo",
                    "hunter_dodge",
                    "hunter_just_dodge",
                    "hunter_dash_attack",
                    "hunter_plunge",
                    "hunter_rapid",
                    "hunter_trap",
                    "hunter_mark",
                    "hunter_backstep",
                    "hunter_rain",
                    "hunter_net",
                    "hunter_blast",
                    "hunter_ult",
                    "hunter_ult_evolved",
                    "warrior_basic_1",
                    "warrior_basic_2",
                    "warrior_basic_3",
                    "warrior_heavy",
                    "warrior_heavy_combo",
                    "warrior_dodge",
                    "warrior_just_dodge",
                    "warrior_dash_attack",
                    "warrior_plunge",
                    "warrior_cleave",
                    "warrior_charge",
                    "warrior_guard",
                    "warrior_slam",
                    "warrior_whirlwind",
                    "warrior_warcry",
                    "warrior_counter",
                    "warrior_ult",
                    "warrior_ult_evolved",
                    "mage_basic_1",
                    "mage_basic_2",
                    "mage_basic_3",
                    "mage_heavy",
                    "mage_heavy_combo",
                    "mage_dodge",
                    "mage_just_dodge",
                    "mage_dash_attack",
                    "mage_plunge",
                    "mage_fireball",
                    "mage_frost_nova",
                    "mage_sanctuary",
                    "mage_chain_lightning",
                    "mage_blink",
                    "mage_arcane_orb",
                    "mage_gravity",
                    "mage_ult",
                    "mage_ult_evolved",
                    "assassin_basic_1",
                    "assassin_basic_2",
                    "assassin_basic_3",
                    "assassin_heavy",
                    "assassin_heavy_combo",
                    "assassin_dodge",
                    "assassin_just_dodge",
                    "assassin_dash_attack",
                    "assassin_plunge",
                    "assassin_shadow_step",
                    "assassin_venom",
                    "assassin_flurry",
                    "assassin_smoke",
                    "assassin_shuriken",
                    "assassin_detonate",
                    "assassin_cull",
                    "assassin_ult",
                    "assassin_ult_evolved",
                    "priest_basic_1",
                    "priest_basic_2",
                    "priest_basic_3",
                    "priest_heavy",
                    "priest_heavy_combo",
                    "priest_dodge",
                    "priest_just_dodge",
                    "priest_dash_attack",
                    "priest_plunge",
                    "priest_heal",
                    "priest_smite",
                    "priest_aegis",
                    "priest_bloom",
                    "priest_purify",
                    "priest_blessing",
                    "priest_lance",
                    "priest_ult",
                    "priest_ult_evolved",
                    "necromancer_basic_1",
                    "necromancer_basic_2",
                    "necromancer_basic_3",
                    "necromancer_heavy",
                    "necromancer_heavy_combo",
                    "necromancer_dodge",
                    "necromancer_just_dodge",
                    "necromancer_dash_attack",
                    "necromancer_plunge",
                    "necromancer_summon",
                    "necromancer_curse",
                    "necromancer_drain",
                    "necromancer_frost_scythe",
                    "necromancer_bone_prison",
                    "necromancer_corpse_burst",
                    "necromancer_wraith_armor",
                    "necromancer_ult",
                    "necromancer_ult_evolved");
    public static final List<String> BUNDLED_IDS = BUNDLED_CLIP_IDS;
    public static final String BUNDLED_RESOURCE_PREFIX = "/fugu-companion/motions/";
    public static final long DEFAULT_POLL_INTERVAL_MS = 500L;

    private record CachedFile(
            Instant mtime,
            long size,
            MotionTimeline lastValidClip,
            String error) {}

    private final Map<String, MotionTimeline> bundledClips;
    private final Map<Path, CachedFile> fileCache = new HashMap<>();
    private Map<String, MotionTimeline> activeClips;
    private Map<Path, String> lastErrors = Map.of();
    private Path primaryDir;
    private Path customDir;
    private String customDirError;
    private long lastPollMs = Long.MIN_VALUE;
    private long revision = 1L;

    public MotionTimelineLibrary() {
        this(null, null);
    }

    public MotionTimelineLibrary(Path primaryDir, Path customDir) {
        this.bundledClips = loadBundledClips();
        this.activeClips = this.bundledClips;
        configure(primaryDir, customDir);
    }

    public static MotionTimelineLibrary forGameDir(Path gameDir, String customMotionDir) {
        MotionTimelineLibrary lib = new MotionTimelineLibrary();
        lib.configureForGameDir(gameDir, customMotionDir);
        return lib;
    }

    public static Path resolvePrimaryDir(Path gameDir) {
        if (gameDir == null) {
            return null;
        }
        return gameDir.resolve("config").resolve("fugu-companion").resolve("motions");
    }

    public static Path resolveCustomDir(String customMotionDir) {
        if (customMotionDir == null || customMotionDir.isBlank()) {
            return null;
        }
        try {
            return Path.of(customMotionDir.trim()).toAbsolutePath().normalize();
        } catch (InvalidPathException ex) {
            return null;
        }
    }

    public synchronized void configureForGameDir(Path gameDir, String customMotionDir) {
        Path primary = resolvePrimaryDir(gameDir);
        Path custom = null;
        String err = null;
        if (customMotionDir != null && !customMotionDir.isBlank()) {
            String trimmed = customMotionDir.trim();
            try {
                custom = Path.of(trimmed).toAbsolutePath().normalize();
            } catch (InvalidPathException ex) {
                String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                err = "Invalid motionDir '" + trimmed + "': " + msg;
            }
        }
        this.customDirError = err;
        configureInternal(primary, custom);
    }

    public synchronized void configure(Path primaryDir, Path customDir) {
        this.customDirError = null;
        configureInternal(primaryDir, customDir);
    }

    private void configureInternal(Path primaryDir, Path customDir) {
        Path normPrimary = primaryDir == null ? null : primaryDir.toAbsolutePath().normalize();
        Path normCustom = customDir == null ? null : customDir.toAbsolutePath().normalize();
        if (normPrimary != null && normPrimary.equals(normCustom)) {
            normCustom = null;
        }
        this.primaryDir = normPrimary;
        this.customDir = normCustom;
        this.fileCache.clear();
        this.lastPollMs = Long.MIN_VALUE;
        scanDirectories(false);
    }

    public synchronized void poll(long nowMillis) {
        if (lastPollMs != Long.MIN_VALUE && nowMillis - lastPollMs < DEFAULT_POLL_INTERVAL_MS) {
            return;
        }
        lastPollMs = nowMillis;
        reloadIfChanged();
    }

    public synchronized boolean reloadIfChanged() {
        return scanDirectories(false);
    }

    public synchronized boolean reload() {
        return scanDirectories(true);
    }

    public synchronized Optional<MotionTimeline> get(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(activeClips.get(id));
    }

    public synchronized List<String> listIds() {
        List<String> ids = new ArrayList<>(activeClips.keySet());
        Collections.sort(ids);
        return Collections.unmodifiableList(ids);
    }

    public synchronized Map<String, MotionTimeline> all() {
        return activeClips;
    }

    public synchronized Map<Path, String> lastErrors() {
        return lastErrors;
    }

    public synchronized long revision() {
        return revision;
    }

    public synchronized Path primaryDir() {
        return primaryDir;
    }

    public synchronized Path customDir() {
        return customDir;
    }

    public synchronized String customDirError() {
        return customDirError;
    }

    private boolean scanDirectories(boolean forceReparse) {
        List<Path> primaryFiles = listJsonFiles(primaryDir);
        List<Path> customFiles = listJsonFiles(customDir);

        Set<Path> seen = new HashSet<>(primaryFiles.size() + customFiles.size());
        seen.addAll(primaryFiles);
        seen.addAll(customFiles);

        boolean changed = fileCache.keySet().retainAll(seen);
        Map<Path, String> errors = new LinkedHashMap<>();
        if (customDirError != null) {
            errors.put(Path.of("motionDir"), customDirError);
        }

        for (Path p : primaryFiles) {
            changed |= inspectFile(p, forceReparse, errors);
        }
        for (Path p : customFiles) {
            changed |= inspectFile(p, forceReparse, errors);
        }

        Map<String, MotionTimeline> merged = new LinkedHashMap<>(bundledClips);
        for (Path p : primaryFiles) {
            CachedFile cached = fileCache.get(p);
            if (cached != null && cached.lastValidClip() != null) {
                merged.put(cached.lastValidClip().id(), cached.lastValidClip());
            }
        }
        for (Path p : customFiles) {
            CachedFile cached = fileCache.get(p);
            if (cached != null && cached.lastValidClip() != null) {
                merged.put(cached.lastValidClip().id(), cached.lastValidClip());
            }
        }

        Map<String, MotionTimeline> immutableMerged = Collections.unmodifiableMap(merged);
        boolean mapChanged = !immutableMerged.equals(this.activeClips);
        this.activeClips = immutableMerged;
        this.lastErrors = Collections.unmodifiableMap(errors);
        if (changed || mapChanged) {
            revision++;
            return true;
        }
        return false;
    }

    private boolean inspectFile(Path file, boolean forceReparse, Map<Path, String> errors) {
        CachedFile prev = fileCache.get(file);
        Instant mtime;
        long size;
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            mtime = attrs.lastModifiedTime().toInstant();
            size = attrs.size();
        } catch (IOException ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            errors.put(file, msg);
            if (prev != null && prev.lastValidClip() != null) {
                fileCache.put(file, new CachedFile(prev.mtime(), prev.size(), prev.lastValidClip(), msg));
            }
            return false;
        }

        if (!forceReparse && prev != null && mtime.equals(prev.mtime()) && size == prev.size()) {
            if (prev.error() != null) {
                errors.put(file, prev.error());
            }
            return false;
        }

        try {
            MotionTimeline clip = MotionTimelineJson.parse(file);
            fileCache.put(file, new CachedFile(mtime, size, clip, null));
            return true;
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            errors.put(file, msg);
            MotionTimeline fallback = prev == null ? null : prev.lastValidClip();
            fileCache.put(file, new CachedFile(mtime, size, fallback, msg));
            return false;
        }
    }

    private static List<Path> listJsonFiles(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private static Map<String, MotionTimeline> loadBundledClips() {
        Map<String, MotionTimeline> out = new LinkedHashMap<>();
        for (String id : BUNDLED_CLIP_IDS) {
            String resourcePath = BUNDLED_RESOURCE_PREFIX + id + ".json";
            try (InputStream in = MotionTimelineLibrary.class.getResourceAsStream(resourcePath)) {
                if (in == null) {
                    continue;
                }
                String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                MotionTimeline clip = MotionTimelineJson.parse(json);
                out.put(clip.id(), clip);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to load bundled motion resource: " + resourcePath, ex);
            }
        }
        return Collections.unmodifiableMap(out);
    }
}
