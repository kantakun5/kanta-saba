package dev.fugu.raid;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Fault-injectable {@link RaidRecoveryStore.FileOps} used only by recovery tests. Each flag makes
 * exactly one filesystem primitive throw {@link IOException}, so the store's fail-closed and
 * quarantine paths can be exercised without touching production code.
 */
final class RecoveryFileOps implements RaidRecoveryStore.FileOps {
    boolean failWrite;
    boolean failMove;
    boolean failDelete;
    boolean failRead;
    boolean failCopy;

    static RecoveryFileOps normal() {
        return new RecoveryFileOps();
    }

    @Override
    public void write(Path path, String content) throws IOException {
        if (failWrite) {
            throw new IOException("injected write failure");
        }
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    @Override
    public void moveAtomicOrReplace(Path source, Path target) throws IOException {
        if (failMove) {
            throw new IOException("injected move failure");
        }
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public boolean deleteIfExists(Path path) throws IOException {
        if (failDelete) {
            throw new IOException("injected delete failure");
        }
        return Files.deleteIfExists(path);
    }

    @Override
    public boolean exists(Path path) {
        return Files.exists(path);
    }

    @Override
    public String readString(Path path) throws IOException {
        if (failRead) {
            throw new IOException("injected read failure");
        }
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Override
    public void createDirectories(Path dir) throws IOException {
        Files.createDirectories(dir);
    }

    @Override
    public void copy(Path source, Path target) throws IOException {
        if (failCopy) {
            throw new IOException("injected copy failure");
        }
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
}
