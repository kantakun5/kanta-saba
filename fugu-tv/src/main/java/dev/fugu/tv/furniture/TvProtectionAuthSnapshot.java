package dev.fugu.tv.furniture;

import dev.fugu.tv.config.TvPluginConfig;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Pre-contract protection authorization snapshot. Synthetic
 * BlockPlace/BlockBreak/BlockMultiPlace events are never issued. Providers are
 * pre-checked (contract v1, non-blocking, declared <=5ms, no-IO/no-lock/no-network)
 * before any query; per-adapter 5ms and total 15ms are enforced again post-hoc.
 */
public final class TvProtectionAuthSnapshot {

    public interface RegionQuery {
        String providerName();
        String providerVersion();
        String jarSha256();
        int contractVersion();
        boolean nonBlockingContract();
        int maxDeclaredMainThreadMicros();
        boolean noIoNoLockNoNetworkDeclared();
        long registrationGeneration();
        boolean queryBlocked(UUID worldUuid, int x, int y, int z, UUID actorUuid) throws Exception;
    }

    public enum DenyReason {
        NONE, POLICY_SCHEMA, WORLD_NOT_APPROVED, APPROVED_PLUGIN_MISMATCH,
        PROVIDER_CONTRACT, PROVIDER_RUNTIME, ADAPTER_TIMEOUT, TOTAL_TIMEOUT, BLOCKED
    }

    public record CaptureResult(DenyReason reason, TvProtectionAuthSnapshot snapshot) {
        public boolean allowed() {
            return reason == DenyReason.NONE && snapshot != null && !snapshot.blocked();
        }
    }

    private final String worldName;
    private final UUID worldUuid;
    private final int x;
    private final int y;
    private final int z;
    private final UUID actorUuid;
    private final boolean blocked;
    private final String authDigest;
    private final long capturedAtMonoMs;
    private final long freshnessMaxMs;
    private final long adapterMaxMicros;
    private final long totalMaxMicros;
    private final Map<String, String> providerDigests;

    private TvProtectionAuthSnapshot(String worldName, UUID worldUuid, int x, int y, int z, UUID actorUuid,
            boolean blocked, String authDigest, long capturedAtMonoMs, long freshnessMaxMs,
            long adapterMaxMicros, long totalMaxMicros, Map<String, String> providerDigests) {
        this.worldName = worldName;
        this.worldUuid = worldUuid;
        this.x = x;
        this.y = y;
        this.z = z;
        this.actorUuid = actorUuid;
        this.blocked = blocked;
        this.authDigest = authDigest;
        this.capturedAtMonoMs = capturedAtMonoMs;
        this.freshnessMaxMs = freshnessMaxMs;
        this.adapterMaxMicros = adapterMaxMicros;
        this.totalMaxMicros = totalMaxMicros;
        this.providerDigests = Map.copyOf(providerDigests);
    }

    public static CaptureResult capture(TvPluginConfig cfg, String worldName, UUID worldUuid,
            int x, int y, int z, UUID actorUuid, List<RegionQuery> providers,
            Map<String, String> runningPluginDigests, long nowMonoMs) {
        if (cfg == null || cfg.policySchemaVersion() != 1) {
            return new CaptureResult(DenyReason.POLICY_SCHEMA, null);
        }
        if (!cfg.worldApproved(worldName)) {
            return new CaptureResult(DenyReason.WORLD_NOT_APPROVED, null);
        }
        // Approved non-region plugins must match exactly {name, version, jarSha256}.
        for (TvPluginConfig.ApprovedPlugin approved : cfg.approvedNonRegionPlugins()) {
            String actual = runningPluginDigests == null ? null : runningPluginDigests.get(approved.name());
            if (actual == null || !actual.equals(approved.jarSha256())) {
                return new CaptureResult(DenyReason.APPROVED_PLUGIN_MISMATCH, null);
            }
        }
        List<RegionQuery> sorted = new ArrayList<>(providers == null ? List.of() : providers);
        TvPluginConfig.WorldProtectionPolicy policy = cfg.worldPolicy(worldName);
        if (policy != null) {
            for (String required : policy.requiredRegionProviders()) {
                boolean present = sorted.stream().anyMatch(p -> required.equals(p.providerName()));
                if (!present) {
                    return new CaptureResult(DenyReason.PROVIDER_CONTRACT, null);
                }
            }
        }
        for (RegionQuery p : sorted) {
            if (p.contractVersion() != 1 || !p.nonBlockingContract()
                    || p.maxDeclaredMainThreadMicros() > cfg.protectionAdapterMaxMicros()
                    || !p.noIoNoLockNoNetworkDeclared()) {
                return new CaptureResult(DenyReason.PROVIDER_CONTRACT, null);
            }
        }
        boolean blocked = false;
        long totalStart = System.nanoTime();
        Map<String, String> digests = new TreeMap<>();
        for (RegionQuery p : sorted) {
            long start = System.nanoTime();
            boolean result;
            try {
                result = p.queryBlocked(worldUuid, x, y, z, actorUuid);
            } catch (Exception e) {
                return new CaptureResult(DenyReason.PROVIDER_RUNTIME, null);
            }
            long elapsedMicros = (System.nanoTime() - start) / 1_000L;
            if (elapsedMicros > cfg.protectionAdapterMaxMicros()) {
                return new CaptureResult(DenyReason.ADAPTER_TIMEOUT, null);
            }
            blocked = blocked || result;
            digests.put(p.providerName(), p.providerVersion() + ":" + p.jarSha256()
                    + ":" + p.registrationGeneration() + ":" + result);
        }
        long totalMicros = (System.nanoTime() - totalStart) / 1_000L;
        if (totalMicros > cfg.protectionTotalMaxMicros()) {
            return new CaptureResult(DenyReason.TOTAL_TIMEOUT, null);
        }
        String canonical = worldName + "|" + worldUuid + "|" + x + "," + y + "," + z + "|" + actorUuid
                + "|" + digests;
        String digest = sha256(canonical);
        TvProtectionAuthSnapshot snap = new TvProtectionAuthSnapshot(worldName, worldUuid, x, y, z, actorUuid,
                blocked, digest, nowMonoMs, cfg.protectionFreshnessMaxMs(),
                cfg.protectionAdapterMaxMicros(), cfg.protectionTotalMaxMicros(), digests);
        return new CaptureResult(blocked ? DenyReason.BLOCKED : DenyReason.NONE, snap);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean isFresh(long nowMonoMs) {
        return nowMonoMs >= capturedAtMonoMs && nowMonoMs - capturedAtMonoMs <= freshnessMaxMs;
    }

    /** Time-independent digest comparison (variable time excluded from digest). */
    public boolean digestMatches(TvProtectionAuthSnapshot other) {
        return other != null && authDigest.equals(other.authDigest);
    }

    public boolean blocked() { return blocked; }
    public String authDigest() { return authDigest; }
    public String worldName() { return worldName; }
    public UUID worldUuid() { return worldUuid; }
    public int x() { return x; }
    public int y() { return y; }
    public int z() { return z; }
    public UUID actorUuid() { return actorUuid; }
    public long capturedAtMonoMs() { return capturedAtMonoMs; }
    public long adapterMaxMicros() { return adapterMaxMicros; }
    public long totalMaxMicros() { return totalMaxMicros; }
    public long freshnessMaxMs() { return freshnessMaxMs; }
    public Map<String, String> providerDigests() { return providerDigests; }
}
