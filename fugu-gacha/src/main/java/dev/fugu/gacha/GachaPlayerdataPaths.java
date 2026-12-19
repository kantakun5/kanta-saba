package dev.fugu.gacha;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Independent playerdata path resolution (design contract 1.2). Deliberately does not reuse
 * {@code PlayerdataPaths} from fugu-core: that helper silently falls back to the world folder
 * and does not detect conflicting candidates.
 *
 * <p>Rules: walk at most 8 ancestors to a {@code levelRoot} ({@code players/} directory or
 * {@code level.dat}); both {@code players/data/<uuid>.dat} and {@code playerdata/<uuid>.dat}
 * existing is a fail-closed conflict; {@code players/} present means only the modern path is
 * legitimate (legacy is never substituted); otherwise the legacy path is used. No level root is
 * fail-closed.
 */
public final class GachaPlayerdataPaths {
    public static final int MAX_ANCESTOR_HOPS = 8;

    private GachaPlayerdataPaths() {}

    public static final class PlayerdataPathException extends IllegalStateException {
        public PlayerdataPathException(String message) {
            super(message);
        }

        public PlayerdataPathException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public enum Kind {
        MODERN,
        LEGACY
    }

    public record ResolvedPlayerPath(Path levelRoot, Path path, Kind kind, Path modern, Path legacy) {}

    public static Path modernPath(Path levelRoot, UUID playerUuid) {
        Objects.requireNonNull(levelRoot, "levelRoot");
        Objects.requireNonNull(playerUuid, "playerUuid");
        return levelRoot.resolve("players").resolve("data").resolve(playerUuid + ".dat");
    }

    public static Path legacyPath(Path levelRoot, UUID playerUuid) {
        Objects.requireNonNull(levelRoot, "levelRoot");
        Objects.requireNonNull(playerUuid, "playerUuid");
        return levelRoot.resolve("playerdata").resolve(playerUuid + ".dat");
    }

    /**
     * Resolves {@code levelRoot} from a world folder (Paper 26.2 may return {@code
     * world/dimensions/minecraft/overworld}). Fails closed when no ancestor qualifies.
     */
    public static Path resolveLevelRoot(Path start) {
        if (start == null) {
            throw new PlayerdataPathException("playerdata start path is null");
        }
        Path current = start.toAbsolutePath().normalize();
        for (int hop = 0; hop <= MAX_ANCESTOR_HOPS && current != null; hop++) {
            if (isLevelRoot(current)) {
                return current;
            }
            current = current.getParent();
        }
        throw new PlayerdataPathException(
                "ambiguous playerdata level root: no players/ or level.dat within "
                        + MAX_ANCESTOR_HOPS + " ancestors of " + start);
    }

    static boolean isLevelRoot(Path path) {
        return Files.isDirectory(path.resolve("players"))
                || Files.isRegularFile(path.resolve("level.dat"));
    }

    /** Resolves the single legitimate playerdata path under an already-found level root. */
    public static ResolvedPlayerPath resolve(Path levelRoot, UUID playerUuid) {
        Objects.requireNonNull(levelRoot, "levelRoot");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Path modern = modernPath(levelRoot, playerUuid);
        Path legacy = legacyPath(levelRoot, playerUuid);
        boolean modernExists = Files.isRegularFile(modern);
        boolean legacyExists = Files.isRegularFile(legacy);
        if (modernExists && legacyExists) {
            throw new PlayerdataPathException(
                    "conflicting playerdata candidates for " + playerUuid + ": " + modern + " and " + legacy);
        }
        boolean hasPlayersDir = Files.isDirectory(levelRoot.resolve("players"));
        boolean hasLevelDat = Files.isRegularFile(levelRoot.resolve("level.dat"));
        if (!hasPlayersDir && !hasLevelDat) {
            throw new PlayerdataPathException(
                    "unknown playerdata attribution: neither players/ nor level.dat under " + levelRoot);
        }
        if (hasPlayersDir) {
            return new ResolvedPlayerPath(levelRoot, modern, Kind.MODERN, modern, legacy);
        }
        return new ResolvedPlayerPath(levelRoot, legacy, Kind.LEGACY, modern, legacy);
    }

    /** Convenience: resolve level root from a world folder, then the player path. */
    public static ResolvedPlayerPath resolveFrom(Path worldFolder, UUID playerUuid) {
        return resolve(resolveLevelRoot(worldFolder), playerUuid);
    }

    public static boolean hasAmbiguousCandidates(Path levelRoot, UUID playerUuid) {
        return Files.isRegularFile(modernPath(levelRoot, playerUuid))
                && Files.isRegularFile(legacyPath(levelRoot, playerUuid));
    }

    // ---- Bukkit entry points (empty-world guarded) ----

    /** Resolves from the first loaded world; empty world list falls back to server.properties. */
    public static Path resolveLevelRootFromServer() {
        if (!Bukkit.getWorlds().isEmpty()) {
            World first = Bukkit.getWorlds().get(0);
            if (first != null && first.getWorldFolder() != null) {
                return resolveLevelRoot(first.getWorldFolder().toPath());
            }
        }
        Path container = Bukkit.getWorldContainer() == null ? null : Bukkit.getWorldContainer().toPath();
        if (container == null) {
            throw new PlayerdataPathException("empty world list and no world container");
        }
        String levelName = readLevelName(container.resolve("server.properties"));
        Path worldFolder = container.resolve(levelName);
        if (!Files.isDirectory(worldFolder)) {
            throw new PlayerdataPathException(
                    "empty world list and level folder missing: " + worldFolder);
        }
        return resolveLevelRoot(worldFolder);
    }

    public static ResolvedPlayerPath resolveForPlayer(UUID playerUuid) {
        return resolve(resolveLevelRootFromServer(), playerUuid);
    }

    public static ResolvedPlayerPath resolveForPlayer(Player player) {
        Objects.requireNonNull(player, "player");
        if (player.getWorld() != null && player.getWorld().getWorldFolder() != null) {
            return resolveFrom(player.getWorld().getWorldFolder().toPath(), player.getUniqueId());
        }
        return resolveForPlayer(player.getUniqueId());
    }

    static String readLevelName(Path serverProperties) {
        if (serverProperties == null || !Files.isRegularFile(serverProperties)) {
            return "world";
        }
        Properties props = new Properties();
        try (var in = Files.newInputStream(serverProperties)) {
            props.load(in);
        } catch (IOException ex) {
            throw new PlayerdataPathException("server.properties unreadable: " + serverProperties, ex);
        }
        String name = props.getProperty("level-name", "world");
        return name == null || name.isBlank() ? "world" : name.trim();
    }
}
