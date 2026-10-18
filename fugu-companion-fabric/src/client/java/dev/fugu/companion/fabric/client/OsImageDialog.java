package dev.fugu.companion.fabric.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native open-file dialog, only when LWJGL tinyfd is on the classpath. Called off the render thread. */
public final class OsImageDialog {
    public enum Status {
        OK,
        CANCELLED,
        BUSY,
        UNAVAILABLE,
        FAILED
    }

    public record Choice(Status status, Path path) {
        static Choice of(Status status) {
            return new Choice(status, null);
        }
    }

    private static final AtomicBoolean OPEN = new AtomicBoolean();
    private static final boolean PRESENT = probe();

    private OsImageDialog() {}

    public static boolean available() {
        return PRESENT;
    }

    public static Choice choose(Path directory) {
        if (!PRESENT) {
            return Choice.of(Status.UNAVAILABLE);
        }
        if (!OPEN.compareAndSet(false, true)) {
            return Choice.of(Status.BUSY);
        }
        try {
            String start = "";
            if (directory != null && Files.isDirectory(directory)) {
                start = directory.toAbsolutePath().toString();
                if (!start.endsWith("\\") && !start.endsWith("/")) {
                    start = start + java.io.File.separator;
                }
            }
            Path path = TinyFdImageDialog.choose(start);
            if (path == null) {
                return Choice.of(Status.CANCELLED);
            }
            return new Choice(Status.OK, path);
        } catch (Throwable t) {
            return Choice.of(Status.FAILED);
        } finally {
            OPEN.set(false);
        }
    }

    private static boolean probe() {
        try {
            Class.forName("org.lwjgl.util.tinyfd.TinyFileDialogs");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
