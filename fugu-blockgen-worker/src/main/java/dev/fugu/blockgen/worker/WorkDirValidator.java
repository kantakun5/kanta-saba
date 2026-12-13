package dev.fugu.blockgen.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Objects;

/**
 * Validates the isolated OS work directory at startup.
 * Rejects symlink / NTFS junction (reparse point, {@code isOther()}) components,
 * and any overlap with repository / Paper-server protected markers.
 * No privilege escalation is attempted; callers fail closed on rejection.
 */
public final class WorkDirValidator {
    private static final List<String> MARKERS = List.of(
            "settings.gradle.kts", ".git", "server.properties", "paper-global.yml", "pins.json", "secrets");

    private WorkDirValidator() {}

    /** Normalizes, validates and creates {@code <workDir>} plus its isolated {@code tmp/} subdir. */
    public static Path validateAndCreate(Path workDir) {
        Path normalized = normalize(workDir);
        validateNoLinks(normalized);
        validateNoMarkers(normalized);
        try {
            if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
                BasicFileAttributes attrs = Files.readAttributes(normalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isDirectory()) {
                    throw new IllegalArgumentException("work-dir is not a directory");
                }
            }
            Files.createDirectories(normalized);
            // Re-check after creation (guards against TOCTOU-ish surprises in tests).
            validateNoLinks(normalized);
            Path tmp = normalized.resolve("tmp");
            if (Files.exists(tmp, LinkOption.NOFOLLOW_LINKS)) {
                checkComponent(tmp);
                if (!Files.isDirectory(tmp, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("work-dir tmp is not a directory");
                }
            } else {
                Files.createDirectories(tmp);
            }
            validateNoMarkers(normalized.resolve("tmp"));
        } catch (IOException ex) {
            throw new IllegalArgumentException("work-dir validation failed: IO", ex);
        }
        return normalized;
    }

    /** Validation-only variant (no creation) for tests/startup preflight. */
    public static Path validate(Path workDir) {
        Path normalized = normalize(workDir);
        validateNoLinks(normalized);
        validateNoMarkers(normalized);
        return normalized;
    }

    static Path normalize(Path workDir) {
        Objects.requireNonNull(workDir, "workDir");
        // Absolute + lexical normalization only; deliberately no toRealPath()/link resolution.
        return workDir.toAbsolutePath().normalize();
    }

    static void validateNoLinks(Path normalized) {
        Path root = normalized.getRoot();
        Path cur = root;
        if (cur != null) checkComponent(cur);
        for (Path part : normalized) {
            cur = cur == null ? part : cur.resolve(part);
            checkComponent(cur);
        }
    }

    private static void checkComponent(Path p) {
        try {
            if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return;
            if (Files.isSymbolicLink(p)) {
                throw new IllegalArgumentException("work-dir contains a symlink component");
            }
            BasicFileAttributes attrs =
                    Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isOther()) {
                throw new IllegalArgumentException("work-dir contains a reparse/junction component");
            }
        } catch (IOException ex) {
            throw new IllegalArgumentException("work-dir validation failed: IO", ex);
        }
    }

    static void validateNoMarkers(Path normalized) {
        // Check the directory itself and every ancestor for protected markers.
        for (Path cur = normalized; cur != null; cur = cur.getParent()) {
            for (String marker : MARKERS) {
                if (Files.exists(cur.resolve(marker), LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("work-dir overlaps a protected area");
                }
            }
        }
    }
}
