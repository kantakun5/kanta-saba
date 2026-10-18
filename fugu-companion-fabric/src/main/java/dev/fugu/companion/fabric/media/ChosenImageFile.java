package dev.fugu.companion.fabric.media;

import java.nio.file.Path;

/** Local path from an OS file dialog. Never sent to Paper. */
public final class ChosenImageFile {
    private ChosenImageFile() {}

    public static Path path(String directory, String name) {
        if (directory == null || directory.isBlank() || name == null || name.isBlank()) {
            return null;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.indexOf('*') >= 0 || trimmed.indexOf('?') >= 0) {
            return null;
        }
        return Path.of(directory).resolve(trimmed);
    }
}
