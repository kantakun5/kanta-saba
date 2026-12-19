package dev.fugu.companion.fabric.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;
import java.util.UUID;

/**
 * Properties の読み込みと、原子的更新（temp + move）を提供する。
 * 書き込みは {@code Properties.store(OutputStream, ...)}（ISO-8859-1 + \\u エスケープ）に揃え、
 * {@code InputStream} で読む Lane1 側（autojoin.properties 等）と文字コードを一致させる。
 * 読み込みは UTF-8 Reader 側でも行える（書き出しは ASCII エスケープ済みのため両対応）。
 */
public final class PropertiesFiles {
    private PropertiesFiles() {
    }

    public static Properties load(Path path) throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(path);
             Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    public static void storeAtomic(Path path, Properties properties) throws IOException {
        Path target = path.toAbsolutePath();
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("invalid properties path");
        }
        Files.createDirectories(parent);
        String fileName = target.getFileName() == null ? "properties" : target.getFileName().toString();
        Path temp = parent.resolve(fileName + ".tmp-" + UUID.randomUUID());
        boolean moved = false;
        try {
            try (OutputStream output = Files.newOutputStream(
                    temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                properties.store(output, null);
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
        }
    }
}
