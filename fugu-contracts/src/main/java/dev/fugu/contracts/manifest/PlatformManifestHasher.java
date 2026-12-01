package dev.fugu.contracts.manifest;

import dev.fugu.contracts.codec.CanonicalJson;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Derives deployment_id / client_contract_id from canonical content.
 *
 * <p>deployment_id covers only the server BOM: schema version, the Core service API version, the
 * SQLite profile, and REQUIRED_SERVER artifacts (id/version/sha256). Client and optional bridge
 * artifacts are intentionally excluded so client-only releases do not change the server identity.
 */
public final class PlatformManifestHasher {
    public static final String DEPLOYMENT_ID_FIELD = "deployment_id";
    public static final String CLIENT_CONTRACT_ID_FIELD = "client_contract_id";

    private PlatformManifestHasher() {}

    public static String deploymentId(Map<String, ?> serverBom) {
        return deploymentId(serverBom, Map.of());
    }

    /**
     * Computes the server BOM identity. {@code resolvedShaById} supplies actual hashes for
     * {@code COMPUTE_AT_PREFLIGHT} entries. A required server artifact with an unresolved hash
     * fails closed instead of being hashed as a placeholder.
     */
    public static String deploymentId(
            Map<String, ?> serverBom, Map<String, String> resolvedShaById) {
        Objects.requireNonNull(serverBom, "serverBom");
        Map<String, String> resolved =
                resolvedShaById == null ? Map.of() : resolvedShaById;
        Map<String, Object> canonical = new TreeMap<>();

        Object schema = first(serverBom, "schemaVersion", "schema_version");
        if (schema != null) {
            canonical.put("schemaVersion", schema);
        }

        Object apiVersions = first(serverBom, "apiVersions", "api_versions");
        if (apiVersions instanceof Map<?, ?> api) {
            Object coreServiceApi = first(api, "coreServiceApi", "core_service_api");
            if (coreServiceApi != null) {
                canonical.put("apiVersions", Map.of("coreServiceApi", coreServiceApi));
            }
        }

        Object sqlite = first(serverBom, "sqliteProfile", "sqlite_profile");
        if (sqlite != null) {
            canonical.put("sqliteProfile", normalize(sqlite));
        }

        List<Map<String, Object>> artifacts = new ArrayList<>();
        Object rawArtifacts = serverBom.get("artifacts");
        if (rawArtifacts instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> artifact)) {
                    continue;
                }
                Object participation = first(artifact, "bomParticipation", "bom_participation");
                if (participation == null
                        || BomParticipation.parseExact(String.valueOf(participation))
                                != BomParticipation.REQUIRED_SERVER) {
                    continue;
                }
                String id = text(artifact.get("id"));
                String version = text(artifact.get("version"));
                String sha = text(artifact.get("sha256"));
                if (id == null || version == null) {
                    throw new IllegalArgumentException(
                            "REQUIRED_SERVER artifact needs id and version");
                }
                // BUG-065: Only substitute resolvedShaById when manifest declared COMPUTE_AT_PREFLIGHT.
                String effective;
                if ("COMPUTE_AT_PREFLIGHT".equals(sha)) {
                    effective = resolved.get(id);
                } else {
                    String candidate = resolved.get(id);
                    if (candidate != null
                            && !candidate.isBlank()
                            && sha != null
                            && !candidate.equalsIgnoreCase(sha)) {
                        throw new IllegalArgumentException(
                                "REQUIRED_SERVER artifact " + id + " resolved sha256 conflicts with pinned sha256");
                    }
                    effective = sha;
                }
                if (!isSha256(effective)) {
                    throw new IllegalArgumentException(
                            "REQUIRED_SERVER artifact " + id + " has unresolved sha256");
                }
                Map<String, Object> entry = new TreeMap<>();
                entry.put("id", id);
                entry.put("version", version);
                entry.put("sha256", effective.toLowerCase(Locale.ROOT));
                artifacts.add(entry);
            }
        }
        if (artifacts.isEmpty()) {
            throw new IllegalArgumentException("no REQUIRED_SERVER artifacts");
        }
        artifacts.sort(Comparator.comparing(a -> String.valueOf(a.get("id"))));
        canonical.put("artifacts", artifacts);
        return CanonicalJson.encodeAndHashHex(canonical);
    }

    public static String clientContractId(Map<String, ?> clientContract) {
        return hashExcluding(
                clientContract, CLIENT_CONTRACT_ID_FIELD, "clientContractId");
    }

    public static String hashExcluding(Map<String, ?> source, String... excludedFields) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(excludedFields, "excludedFields");
        Map<String, Object> filtered = new TreeMap<>();
        for (Map.Entry<String, ?> entry : source.entrySet()) {
            boolean excluded = false;
            for (String field : excludedFields) {
                if (field.equals(entry.getKey())) {
                    excluded = true;
                    break;
                }
            }
            if (!excluded) {
                filtered.put(entry.getKey(), normalize(entry.getValue()));
            }
        }
        return CanonicalJson.encodeAndHashHex(filtered);
    }

    private static Object first(Map<?, ?> map, String a, String b) {
        if (map.containsKey(a)) {
            return map.get(a);
        }
        return map.get(b);
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    static boolean isSha256(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex =
                    (c >= '0' && c <= '9')
                            || (c >= 'a' && c <= 'f')
                            || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static Object normalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("nested map keys must be strings");
                }
                nested.put(key, normalize(entry.getValue()));
            }
            return nested;
        }
        return value;
    }
}
