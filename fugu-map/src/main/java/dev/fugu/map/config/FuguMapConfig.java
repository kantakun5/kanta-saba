package dev.fugu.map.config;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;

/**
 * FuguMap configuration (B-242b section 2.2).
 *
 * <p>The mapped-worlds list is an explicit allowlist (Fail-Closed): an empty or missing
 * configuration always falls back to {@code world, world_nether, world_the_end}, and every
 * world not in the list is treated as a restricted world (no terrain generation, no
 * coordinate publication).
 */
public final class FuguMapConfig {
    public static final String DEFAULT_GATEWAY_HOST = "127.0.0.1";
    public static final int DEFAULT_GATEWAY_INTERNAL_PORT = 8790;
    public static final String DEFAULT_DEPLOYMENT_ID = "dev";
    public static final String DEFAULT_GATEWAY_SECRET_FILE = "map-gateway.secret";
    public static final int DEFAULT_MESHER_MAX_CHUNKS_PER_TICK = 2;
    public static final int DEFAULT_MESHER_QUEUE_CAPACITY = 256;
    public static final long DEFAULT_MESHER_DEBOUNCE_MS = 1000L;
    public static final double DEFAULT_MESHER_MIN_TPS = 19.5;
    public static final int DEFAULT_MESHER_INITIAL_SCAN_MAX_CONCURRENT = 16;
    public static final int DEFAULT_MESHER_INITIAL_SCAN_CHUNKS_PER_SEC = 10;
    public static final long DEFAULT_SHARED_COORD_PIN_TTL_MS = 180_000L;

    private static final Set<String> DEFAULT_MAPPED_WORLDS =
            Set.of("world", "world_nether", "world_the_end");

    private final Set<String> mappedWorlds;
    private final String gatewayHost;
    private final int gatewayInternalPort;
    private final String deploymentId;
    private final String gatewaySecretFile;
    private final boolean production;
    private final int mesherMaxChunksPerTick;
    private final int mesherQueueCapacity;
    private final long mesherDebounceMs;
    private final double mesherMinTps;
    private final int mesherInitialScanMaxConcurrent;
    private final int mesherInitialScanChunksPerSec;
    private final long sharedCoordPinTtlMs;

    public FuguMapConfig(
            Set<String> mappedWorlds,
            String gatewayHost,
            int gatewayInternalPort,
            String deploymentId,
            String gatewaySecretFile,
            boolean production,
            int mesherMaxChunksPerTick,
            int mesherQueueCapacity,
            long mesherDebounceMs,
            double mesherMinTps,
            int mesherInitialScanMaxConcurrent,
            int mesherInitialScanChunksPerSec,
            long sharedCoordPinTtlMs) {
        this.mappedWorlds = sanitizeWorlds(mappedWorlds);
        this.gatewayHost = blankTo(gatewayHost, DEFAULT_GATEWAY_HOST);
        this.gatewayInternalPort = validPort(gatewayInternalPort);
        this.deploymentId = blankTo(deploymentId, DEFAULT_DEPLOYMENT_ID);
        this.gatewaySecretFile = blankTo(gatewaySecretFile, DEFAULT_GATEWAY_SECRET_FILE);
        this.production = production;
        this.mesherMaxChunksPerTick =
                mesherMaxChunksPerTick > 0 ? mesherMaxChunksPerTick : DEFAULT_MESHER_MAX_CHUNKS_PER_TICK;
        this.mesherQueueCapacity =
                mesherQueueCapacity > 0 ? mesherQueueCapacity : DEFAULT_MESHER_QUEUE_CAPACITY;
        this.mesherDebounceMs = mesherDebounceMs >= 0 ? mesherDebounceMs : DEFAULT_MESHER_DEBOUNCE_MS;
        this.mesherMinTps = validMinTps(mesherMinTps);
        this.mesherInitialScanMaxConcurrent = mesherInitialScanMaxConcurrent > 0
                ? mesherInitialScanMaxConcurrent
                : DEFAULT_MESHER_INITIAL_SCAN_MAX_CONCURRENT;
        this.mesherInitialScanChunksPerSec = mesherInitialScanChunksPerSec > 0
                ? mesherInitialScanChunksPerSec
                : DEFAULT_MESHER_INITIAL_SCAN_CHUNKS_PER_SEC;
        this.sharedCoordPinTtlMs =
                sharedCoordPinTtlMs > 0 ? sharedCoordPinTtlMs : DEFAULT_SHARED_COORD_PIN_TTL_MS;
    }

    public static FuguMapConfig defaults() {
        return new FuguMapConfig(
                DEFAULT_MAPPED_WORLDS,
                DEFAULT_GATEWAY_HOST,
                DEFAULT_GATEWAY_INTERNAL_PORT,
                DEFAULT_DEPLOYMENT_ID,
                DEFAULT_GATEWAY_SECRET_FILE,
                false,
                DEFAULT_MESHER_MAX_CHUNKS_PER_TICK,
                DEFAULT_MESHER_QUEUE_CAPACITY,
                DEFAULT_MESHER_DEBOUNCE_MS,
                DEFAULT_MESHER_MIN_TPS,
                DEFAULT_MESHER_INITIAL_SCAN_MAX_CONCURRENT,
                DEFAULT_MESHER_INITIAL_SCAN_CHUNKS_PER_SEC,
                DEFAULT_SHARED_COORD_PIN_TTL_MS);
    }

    public static FuguMapConfig fromConfig(ConfigurationSection cfg) {
        if (cfg == null) {
            return defaults();
        }
        Set<String> worlds = new LinkedHashSet<>();
        for (String world : cfg.getStringList("mapped-worlds")) {
            if (world != null && !world.isBlank()) {
                worlds.add(world.trim());
            }
        }
        String host = cfg.getString("gateway.host", DEFAULT_GATEWAY_HOST);
        int port = cfg.getInt("gateway.internal-port", DEFAULT_GATEWAY_INTERNAL_PORT);
        String deploymentId = cfg.getString("gateway.deployment-id", DEFAULT_DEPLOYMENT_ID);
        String secretFile = cfg.getString("gateway.secret-file", DEFAULT_GATEWAY_SECRET_FILE);
        boolean production = cfg.getBoolean("gateway.production", false);
        int maxChunksPerTick = cfg.getInt("mesher.max-chunks-per-tick", DEFAULT_MESHER_MAX_CHUNKS_PER_TICK);
        int queueCapacity = cfg.getInt("mesher.queue-capacity", DEFAULT_MESHER_QUEUE_CAPACITY);
        long debounceMs = cfg.getLong("mesher.debounce-ms", DEFAULT_MESHER_DEBOUNCE_MS);
        double minTps = cfg.getDouble("mesher.min-tps", DEFAULT_MESHER_MIN_TPS);
        int initialMaxConcurrent = cfg.getInt(
                "mesher.initial-scan-max-concurrent", DEFAULT_MESHER_INITIAL_SCAN_MAX_CONCURRENT);
        int initialChunksPerSec = cfg.getInt(
                "mesher.initial-scan-chunks-per-sec", DEFAULT_MESHER_INITIAL_SCAN_CHUNKS_PER_SEC);
        long sharedTtl = cfg.getLong("shared-coord-pin-ttl-ms", DEFAULT_SHARED_COORD_PIN_TTL_MS);
        return new FuguMapConfig(
                worlds,
                host,
                port,
                deploymentId,
                secretFile,
                production,
                maxChunksPerTick,
                queueCapacity,
                debounceMs,
                minTps,
                initialMaxConcurrent,
                initialChunksPerSec,
                sharedTtl);
    }

    /** Immutable allowlist. Never empty: an empty input falls back to the default whitelist. */
    public Set<String> mappedWorlds() {
        return mappedWorlds;
    }

    /** Fail-Closed allowlist check: only explicitly listed worlds are mapped. */
    public boolean isMappedWorld(String worldName) {
        return worldName != null && mappedWorlds.contains(worldName);
    }

    public String gatewayHost() {
        return gatewayHost;
    }

    public int gatewayInternalPort() {
        return gatewayInternalPort;
    }

    public String deploymentId() {
        return deploymentId;
    }

    public String gatewaySecretFile() {
        return gatewaySecretFile;
    }

    public boolean production() {
        return production;
    }

    public int mesherMaxChunksPerTick() {
        return mesherMaxChunksPerTick;
    }

    public int mesherQueueCapacity() {
        return mesherQueueCapacity;
    }

    public long mesherDebounceMs() {
        return mesherDebounceMs;
    }

    public double mesherMinTps() {
        return mesherMinTps;
    }

    public int mesherInitialScanMaxConcurrent() {
        return mesherInitialScanMaxConcurrent;
    }

    public int mesherInitialScanChunksPerSec() {
        return mesherInitialScanChunksPerSec;
    }

    public long sharedCoordPinTtlMs() {
        return sharedCoordPinTtlMs;
    }

    private static Set<String> sanitizeWorlds(Set<String> worlds) {
        if (worlds == null || worlds.isEmpty()) {
            return DEFAULT_MAPPED_WORLDS;
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String world : worlds) {
            if (world != null && !world.isBlank()) {
                cleaned.add(world.trim());
            }
        }
        return cleaned.isEmpty() ? DEFAULT_MAPPED_WORLDS : Set.copyOf(cleaned);
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static int validPort(int port) {
        return port >= 1 && port <= 65535 ? port : DEFAULT_GATEWAY_INTERNAL_PORT;
    }

    private static double validMinTps(double minTps) {
        return Double.isFinite(minTps) && minTps > 0.0 && minTps <= 20.0 ? minTps : DEFAULT_MESHER_MIN_TPS;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof FuguMapConfig that)) {
            return false;
        }
        return gatewayInternalPort == that.gatewayInternalPort
                && production == that.production
                && mesherMaxChunksPerTick == that.mesherMaxChunksPerTick
                && mesherQueueCapacity == that.mesherQueueCapacity
                && mesherDebounceMs == that.mesherDebounceMs
                && Double.compare(mesherMinTps, that.mesherMinTps) == 0
                && mesherInitialScanMaxConcurrent == that.mesherInitialScanMaxConcurrent
                && mesherInitialScanChunksPerSec == that.mesherInitialScanChunksPerSec
                && sharedCoordPinTtlMs == that.sharedCoordPinTtlMs
                && mappedWorlds.equals(that.mappedWorlds)
                && gatewayHost.equals(that.gatewayHost)
                && deploymentId.equals(that.deploymentId)
                && gatewaySecretFile.equals(that.gatewaySecretFile);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                mappedWorlds,
                gatewayHost,
                gatewayInternalPort,
                deploymentId,
                gatewaySecretFile,
                production,
                mesherMaxChunksPerTick,
                mesherQueueCapacity,
                mesherDebounceMs,
                mesherMinTps,
                mesherInitialScanMaxConcurrent,
                mesherInitialScanChunksPerSec,
                sharedCoordPinTtlMs);
    }

    @Override
    public String toString() {
        return "FuguMapConfig[mappedWorlds=" + mappedWorlds
                + ", gateway=" + gatewayHost + ":" + gatewayInternalPort
                + ", deploymentId=" + deploymentId
                + ", production=" + production
                + ", sharedCoordPinTtlMs=" + sharedCoordPinTtlMs + "]";
    }
}
