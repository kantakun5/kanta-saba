package dev.fugu.companion.fabric.update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * ダウンロード・検証済みパッチを modsDir へ適用する。
 * 新ファイルは先に dest + ".part-&lt;guid&gt;" へコピーして SHA 再検証を済ませてから、
 * 旧ファイル（oldPath 優先。oldPath と別名の dest に既存ファイルがある場合は dest も）を
 * mods/_removed/&lt;yyyyMMdd-HHmmss&gt;-selfupdate[-n]/ へ退避し、最後に一時ファイルを配置する。
 * どれか 1 つでも失敗したら全パッチをロールバックする。
 */
public final class PatchApplier {
    private static final DateTimeFormatter STAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    public record Result(int placedCount, int skippedCount, int evacuatedCount) {
    }

    private record Evacuation(Path originalPath, Path removedPath) {
    }

    private final Clock clock;

    public PatchApplier() {
        this(Clock.systemDefaultZone());
    }

    public PatchApplier(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Result apply(List<UpdateJob.Patch> patches, Path modsDir, Path downloadedFilesDir) throws IOException {
        Objects.requireNonNull(patches, "patches");
        Objects.requireNonNull(modsDir, "modsDir");
        Objects.requireNonNull(downloadedFilesDir, "downloadedFilesDir");
        Files.createDirectories(modsDir);
        List<Evacuation> evacuations = new ArrayList<>();
        List<Path> placed = new ArrayList<>();
        int placedCount = 0;
        int skippedCount = 0;
        int evacuatedCount = 0;
        Path removedDir = null;
        try {
            for (UpdateJob.Patch patch : patches) {
                Path downloaded = downloadedFilesDir.resolve(patch.filename());
                Path dest = modsDir.resolve(patch.filename());
                Path oldPath = patch.oldPath();

                if (oldPath != null && Files.isRegularFile(oldPath) && shaMatches(oldPath, patch.sha256())) {
                    skippedCount++;
                    continue;
                }
                if (Files.isRegularFile(dest) && shaMatches(dest, patch.sha256())) {
                    if (oldPath != null && Files.isRegularFile(oldPath) && !samePath(oldPath, dest)) {
                        if (removedDir == null) {
                            removedDir = allocateRemovedDir(modsDir);
                        }
                        Path removedDest = allocateRemovedDest(removedDir, oldPath);
                        moveNoReplace(oldPath, removedDest);
                        evacuations.add(new Evacuation(oldPath, removedDest));
                        evacuatedCount++;
                    }
                    skippedCount++;
                    continue;
                }

                if (!Files.isRegularFile(downloaded) || !shaMatches(downloaded, patch.sha256())) {
                    throw new IOException("downloaded patch missing or invalid");
                }

                // 退避より先に新ファイルの一時配置と SHA 再検証を済ませる
                Path tempDest = modsDir.resolve(patch.filename() + ".part-" + UUID.randomUUID());
                boolean tempCreated = false;
                try {
                    tempCreated = true;
                    Files.copy(downloaded, tempDest);
                    if (!shaMatches(tempDest, patch.sha256())) {
                        throw new IOException("placed patch sha mismatch");
                    }
                    List<Path> toEvacuate = new ArrayList<>();
                    if (oldPath != null && Files.isRegularFile(oldPath)) {
                        toEvacuate.add(oldPath);
                        if (Files.isRegularFile(dest) && !samePath(oldPath, dest)) {
                            toEvacuate.add(dest);
                        }
                    } else if (Files.isRegularFile(dest)) {
                        toEvacuate.add(dest);
                    }
                    for (Path oldFile : toEvacuate) {
                        if (removedDir == null) {
                            removedDir = allocateRemovedDir(modsDir);
                        }
                        Path removedDest = allocateRemovedDest(removedDir, oldFile);
                        moveNoReplace(oldFile, removedDest);
                        evacuations.add(new Evacuation(oldFile, removedDest));
                        evacuatedCount++;
                    }
                    moveReplace(tempDest, dest);
                    tempCreated = false;
                } catch (IOException | RuntimeException e) {
                    if (tempCreated) {
                        deleteQuietly(tempDest);
                    }
                    throw e;
                }
                placed.add(dest);
                placedCount++;
                if (!shaMatches(dest, patch.sha256())) {
                    throw new IOException("placed patch sha mismatch");
                }
            }
            return new Result(placedCount, skippedCount, evacuatedCount);
        } catch (IOException | RuntimeException e) {
            rollback(placed, evacuations, e);
            throw e;
        }
    }

    private Path allocateRemovedDir(Path modsDir) throws IOException {
        String stamp = STAMP_FORMAT.format(LocalDateTime.now(clock));
        Path base = modsDir.resolve("_removed");
        Path candidate = base.resolve(stamp + "-selfupdate");
        int suffix = 2;
        while (Files.exists(candidate)) {
            candidate = base.resolve(stamp + "-selfupdate-" + suffix);
            suffix++;
        }
        Files.createDirectories(candidate);
        return candidate;
    }

    private static Path allocateRemovedDest(Path removedDir, Path source) throws IOException {
        String name = fileName(source);
        Path candidate = removedDir.resolve(name);
        int suffix = 2;
        while (Files.exists(candidate)) {
            int dot = name.lastIndexOf('.');
            String suffixed = dot > 0
                    ? name.substring(0, dot) + "-" + suffix + name.substring(dot)
                    : name + "-" + suffix;
            candidate = removedDir.resolve(suffixed);
            suffix++;
        }
        return candidate;
    }

    private static void rollback(List<Path> placed, List<Evacuation> evacuations, Throwable primary) {
        for (int i = placed.size() - 1; i >= 0; i--) {
            try {
                Files.deleteIfExists(placed.get(i));
            } catch (Exception e) {
                primary.addSuppressed(e);
            }
        }
        for (int i = evacuations.size() - 1; i >= 0; i--) {
            Evacuation evacuation = evacuations.get(i);
            try {
                Path original = evacuation.originalPath();
                Path parent = original.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                if (Files.exists(original) && !samePath(original, evacuation.removedPath())) {
                    Files.deleteIfExists(original);
                }
                moveNoReplace(evacuation.removedPath(), original);
            } catch (Exception e) {
                primary.addSuppressed(e);
            }
        }
    }

    static boolean shaMatches(Path path, String expectedSha256) throws IOException {
        return Hashes.sha256Hex(path).equalsIgnoreCase(expectedSha256);
    }

    private static boolean samePath(Path left, Path right) {
        String a = left.toAbsolutePath().normalize().toString();
        String b = right.toAbsolutePath().normalize().toString();
        if (a.equalsIgnoreCase(b)) {
            return true;
        }
        try {
            return Files.exists(left) && Files.exists(right) && Files.isSameFile(left, right);
        } catch (IOException e) {
            return false;
        }
    }

    private static String fileName(Path path) throws IOException {
        Path name = path.getFileName();
        if (name == null) {
            throw new IOException("invalid file name");
        }
        return name.toString();
    }

    static void moveNoReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target);
            return;
        } catch (IOException moveFailure) {
            if (Files.exists(target)) {
                throw moveFailure;
            }
            try {
                Files.copy(source, target);
                Files.delete(source);
            } catch (IOException copyFailure) {
                deleteQuietly(target);
                copyFailure.addSuppressed(moveFailure);
                throw copyFailure;
            }
        }
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return;
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            // fallback below
        }
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException moveFailure) {
            try {
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                Files.delete(source);
            } catch (IOException copyFailure) {
                copyFailure.addSuppressed(moveFailure);
                throw copyFailure;
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best effort
        }
    }
}
