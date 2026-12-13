package dev.fugu.companion.bridge;

import dev.fugu.companion.protocol.ActionC2S;
import dev.fugu.map.core.visibility.ApproximateCoordinateObfuscator;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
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

    public record ServerCoordinates(
            String worldName, double x, double y, double z, String rawWorldName) {
        public ServerCoordinates {
            Objects.requireNonNull(worldName, "worldName");
            if (rawWorldName == null || rawWorldName.isBlank()) {
                rawWorldName = worldName;
            }
        }

        /** Back-compat: the raw world name falls back to the display world name. */
        public ServerCoordinates(String worldName, double x, double y, double z) {
            this(worldName, x, y, z, worldName);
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

    @FunctionalInterface
    public interface VisibilityChangeListener {
        void onVisibilityChanged(String playerId, Visibility before, Visibility after);
    }

    @FunctionalInterface
    public interface CoordinateSharedListener {
        void onCoordinateShared(
                String playerId,
                String rawWorldName,
                String displayWorldName,
                double x,
                double y,
                double z,
                long sharedAtMs);
    }

    private static final int DAILY_SALT_BYTES = 32;

    /** Fail-closed default whitelist: only the three vanilla dimensions publish TAB coordinates. */
    private static final Set<String> DEFAULT_MAPPED_WORLDS =
            Set.of("world", "world_nether", "world_the_end");

    private volatile Predicate<String> mappedWorldFilter = DEFAULT_MAPPED_WORLDS::contains;

    private final ServerPositionSource positionSource;
    private final byte[] dailySalt;
    private final Clock clock;
    private final ApproximateCoordinateObfuscator obfuscator;
    private final ConcurrentHashMap<String, Visibility> visibilityByPlayer = new ConcurrentHashMap<>();
    private final Set<VisibilityChangeListener> visibilityChangeListeners =
            ConcurrentHashMap.newKeySet();
    private final Set<CoordinateSharedListener> coordinateSharedListeners =
            ConcurrentHashMap.newKeySet();

    public CoordinateShareService(ServerPositionSource positionSource) {
        this(positionSource, randomDailySalt(), Clock.systemUTC());
    }

    public CoordinateShareService(ServerPositionSource positionSource, byte[] dailySalt, Clock clock) {
        this.positionSource = Objects.requireNonNull(positionSource, "positionSource");
        Objects.requireNonNull(dailySalt, "dailySalt");
        this.dailySalt = dailySalt.clone();
        this.obfuscator = new ApproximateCoordinateObfuscator(this.dailySalt);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    private static byte[] randomDailySalt() {
        byte[] salt = new byte[DAILY_SALT_BYTES];
        new SecureRandom().nextBytes(salt);
        return salt;
    }

    /** Copy of the daily HMAC salt shared with the FuguMap obfuscator. */
    public byte[] dailySalt() {
        return dailySalt.clone();
    }

    /** Replaces the mapped-world filter; {@code null} resets to the default three worlds. */
    public void setMappedWorldFilter(Predicate<String> filter) {
        mappedWorldFilter = filter == null ? DEFAULT_MAPPED_WORLDS::contains : filter;
    }

    /** Fail-closed: null/blank or non-mapped worlds never publish TAB coordinates. */
    public boolean isMappedWorld(String rawWorldName) {
        if (rawWorldName == null || rawWorldName.isBlank()) {
            return false;
        }
        try {
            return mappedWorldFilter.test(rawWorldName);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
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
            case "party" -> Optional.of(Visibility.PARTY);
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
        if (!isMappedWorld(coords.rawWorldName())) {
            return Optional.empty();
        }
        if (visibility == Visibility.APPROXIMATE) {
            coords = approximate(playerId, coords);
        }
        return Optional.of(coords);
    }

    private ServerCoordinates approximate(String playerId, ServerCoordinates coords) {
        UUID playerUuid = parsePlayerUuid(playerId);
        long epochDay = Math.max(0L, clock.instant().atZone(ZoneOffset.UTC).toLocalDate().toEpochDay());
        ApproximateCoordinateObfuscator.ApproximatePoint point =
                obfuscator.snap(playerUuid, coords.rawWorldName(), epochDay, coords.x(), coords.z());
        // Y is never published in APPROXIMATE mode.
        return new ServerCoordinates(
                coords.worldName(),
                point.snappedX(),
                Double.NaN,
                point.snappedZ(),
                coords.rawWorldName());
    }

    private static UUID parsePlayerUuid(String playerId) {
        Objects.requireNonNull(playerId, "playerId");
        try {
            return UUID.fromString(playerId.trim());
        } catch (IllegalArgumentException ex) {
            // Non-UUID ids (tests / legacy) get a stable UUID so the HMAC cell stays deterministic.
            return UUID.nameUUIDFromBytes(playerId.getBytes(StandardCharsets.UTF_8));
        }
    }

    public void setVisibility(String playerId, Visibility visibility) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(visibility, "visibility");
        Visibility before = visibilityOf(playerId);
        visibilityByPlayer.put(playerId, visibility);
        if (before != visibility) {
            for (VisibilityChangeListener listener : new ArrayList<>(visibilityChangeListeners)) {
                try {
                    listener.onVisibilityChanged(playerId, before, visibility);
                } catch (RuntimeException | LinkageError ignored) {
                    // A broken listener must not break visibility changes for other listeners.
                }
            }
        }
    }

    public void addVisibilityChangeListener(VisibilityChangeListener listener) {
        visibilityChangeListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeVisibilityChangeListener(VisibilityChangeListener listener) {
        visibilityChangeListeners.remove(Objects.requireNonNull(listener, "listener"));
    }

    public void addCoordinateSharedListener(CoordinateSharedListener listener) {
        coordinateSharedListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeCoordinateSharedListener(CoordinateSharedListener listener) {
        coordinateSharedListeners.remove(Objects.requireNonNull(listener, "listener"));
    }

    public void notifyCoordinateShared(
            String playerId,
            String rawWorldName,
            String displayWorldName,
            double x,
            double y,
            double z,
            long sharedAtMs) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(rawWorldName, "rawWorldName");
        Objects.requireNonNull(displayWorldName, "displayWorldName");
        for (CoordinateSharedListener listener : new ArrayList<>(coordinateSharedListeners)) {
            try {
                listener.onCoordinateShared(
                        playerId, rawWorldName, displayWorldName, x, y, z, sharedAtMs);
            } catch (RuntimeException | LinkageError ignored) {
                // A broken listener must not break coordinate sharing.
            }
        }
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
