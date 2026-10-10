package dev.fugu.paper.claim;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Resolves player NBT paths across Minecraft layouts.
 *
 * <p>Paper/Minecraft 26.2 stores player files under {@code <levelRoot>/players/data/}. {@link
 * org.bukkit.World#getWorldFolder()} may return a dimension folder such as {@code
 * world/dimensions/minecraft/overworld}, so callers must resolve the level root first.
 */
public final class PlayerdataPaths {
    private PlayerdataPaths() {}

    public static Path resolveLevelRoot(Path worldFolder) {
        Path p = Objects.requireNonNull(worldFolder, "worldFolder").toAbsolutePath().normalize();
        for (int i = 0; i < 8 && p != null; i++) {
            if (Files.isDirectory(p.resolve("players")) || Files.isRegularFile(p.resolve("level.dat"))) {
                return p;
            }
            p = p.getParent();
        }
        return worldFolder.toAbsolutePath().normalize();
    }

    public static Path resolve(Path worldFolder, UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        Path levelRoot = resolveLevelRoot(worldFolder);
        Path modern = levelRoot.resolve("players").resolve("data").resolve(uuid + ".dat");
        if (Files.isRegularFile(modern) || Files.isDirectory(levelRoot.resolve("players"))) {
            return modern;
        }
        return levelRoot.resolve("playerdata").resolve(uuid + ".dat");
    }

    public static boolean isModernLayout(Path worldFolder) {
        Path levelRoot = resolveLevelRoot(worldFolder);
        return Files.isDirectory(levelRoot.resolve("players"));
    }
}
