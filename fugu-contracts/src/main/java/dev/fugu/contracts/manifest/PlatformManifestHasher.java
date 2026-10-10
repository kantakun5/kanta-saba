package dev.fugu.contracts.manifest;

import dev.fugu.contracts.codec.CanonicalJson;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Derives deployment_id / client_contract_id from canonical BOM content, excluding self ID fields.
 */
public final class PlatformManifestHasher {
    public static final String DEPLOYMENT_ID_FIELD = "deployment_id";
    public static final String CLIENT_CONTRACT_ID_FIELD = "client_contract_id";

    private PlatformManifestHasher() {}

    public static String deploymentId(Map<String, ?> serverBom) {
        return hashExcluding(serverBom, DEPLOYMENT_ID_FIELD);
    }

    public static String clientContractId(Map<String, ?> clientContract) {
        return hashExcluding(clientContract, CLIENT_CONTRACT_ID_FIELD);
    }

    public static String hashExcluding(Map<String, ?> source, String excludedField) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(excludedField, "excludedField");
        Map<String, Object> filtered = new TreeMap<>();
        for (Map.Entry<String, ?> entry : source.entrySet()) {
            if (!excludedField.equals(entry.getKey())) {
                filtered.put(entry.getKey(), normalize(entry.getValue()));
            }
        }
        return CanonicalJson.encodeAndHashHex(filtered);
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
