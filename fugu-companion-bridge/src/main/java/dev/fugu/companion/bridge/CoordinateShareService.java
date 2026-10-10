package dev.fugu.companion.bridge;

import dev.fugu.companion.protocol.ActionC2S;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-authoritative coordinate share. Client-declared coordinates in actions are ignored.
 * Default TAB visibility is {@link Visibility#PUBLIC} (D-044).
 */
public final class CoordinateShareService {
    public enum Visibility {
        HIDDEN,
        APPROXIMATE,
        PARTY,
        PUBLIC
    }

    public record ServerCoordinates(String worldName, double x, double y, double z) {
        public ServerCoordinates {
            Objects.requireNonNull(worldName, "worldName");
        }
    }

    public record ShareResult(
            boolean shared,
            Optional<ServerCoordinates> coordinates,
            Visibility visibility,
            boolean ignoredClientDeclaredCoords) {}

    @FunctionalInterface
    public interface ServerPositionSource {
        Optional<ServerCoordinates> currentPosition(String playerId);
    }

    private final ServerPositionSource positionSource;
    private final ConcurrentHashMap<String, Visibility> visibilityByPlayer = new ConcurrentHashMap<>();

    public CoordinateShareService(ServerPositionSource positionSource) {
        this.positionSource = Objects.requireNonNull(positionSource, "positionSource");
    }

    public Visibility visibilityOf(String playerId) {
        return visibilityByPlayer.getOrDefault(playerId, Visibility.PUBLIC);
    }

    public static Optional<Visibility> parseVisibility(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "public", "pub" -> Optional.of(Visibility.PUBLIC);
            case "approximate", "approx", "coarse" -> Optional.of(Visibility.APPROXIMATE);
            case "hidden", "hide", "private" -> Optional.of(Visibility.HIDDEN);
            case "party" -> Optional.empty();
            default -> Optional.empty();
        };
    }

    public Optional<ServerCoordinates> tabCoordinates(String playerId) {
        Visibility visibility = visibilityOf(playerId);
        if (visibility == Visibility.HIDDEN || visibility == Visibility.PARTY) {
            return Optional.empty();
        }
        Optional<ServerCoordinates> serverCoords = positionSource.currentPosition(playerId);
        if (serverCoords.isEmpty()) {
            return Optional.empty();
        }
        ServerCoordinates coords = serverCoords.get();
        if (visibility == Visibility.APPROXIMATE) {
            coords = approximate(coords);
        }
        return Optional.of(coords);
    }

    private static ServerCoordinates approximate(ServerCoordinates coords) {
        return new ServerCoordinates(
                coords.worldName(),
                Math.floor(coords.x() / 100.0) * 100.0,
                Math.floor(coords.y() / 100.0) * 100.0,
                Math.floor(coords.z() / 100.0) * 100.0);
    }

    public void setVisibility(String playerId, Visibility visibility) {
        visibilityByPlayer.put(Objects.requireNonNull(playerId), Objects.requireNonNull(visibility));
    }

    public ShareResult handleAction(String playerId, ActionC2S action) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(action, "action");
        boolean ignoredClient = action.clientDeclaredCoordsPresent();
        if (!ActionC2S.SHARE_COORDINATES.equals(action.actionId())) {
            return new ShareResult(false, Optional.empty(), visibilityOf(playerId), ignoredClient);
        }
        Optional<ServerCoordinates> serverCoords = positionSource.currentPosition(playerId);
        Visibility visibility = visibilityOf(playerId);
        if (serverCoords.isEmpty()) {
            return new ShareResult(false, serverCoords, visibility, ignoredClient);
        }
        // On-the-spot share is always exact. TAB visibility (hidden/approximate) does not apply.
        return new ShareResult(true, serverCoords, visibility, ignoredClient);
    }

    public static String formatChatLine(ServerCoordinates coords) {
        return String.format(
                Locale.ROOT,
                "%s %.1f %.1f %.1f",
                coords.worldName(),
                coords.x(),
                coords.y(),
                coords.z());
    }
}
