package dev.fugu.qol.feature.concrete;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Strict pickup-channel classification (§3.1 Q-10 ③) and {@code bag_deltas_json} accounting.
 * Pure logic only: the caller supplies the before/after facts observed at {@code NORMAL} and
 * {@code MONITOR} priorities plus the {@code .dat} verifications.
 */
public final class ConcretePickupClassifier {

    public enum Channel {
        VANILLA_INVENTORY,
        BAG_OR_CANCELLED_CONSUME,
        ALLAY_OR_DIRECT_CONSUME,
        REMOVED_EXTERNAL,
        ENTITY_REMOVED_UNKNOWN
    }

    public enum RecipientSaveState {
        NOT_APPLICABLE,
        PENDING,
        VERIFIED,
        EXTERNAL_ASYNC_STORE,
        FAILED
    }

    public record BagDelta(String bagInstanceUuid, long beforeCount, long afterCount) {
        public long delta() {
            return afterCount - beforeCount;
        }
    }

    public record BagSnapshot(Map<String, Long> materialCountByBagUuid) {
        public BagSnapshot {
            materialCountByBagUuid =
                    materialCountByBagUuid == null ? Map.of() : Map.copyOf(materialCountByBagUuid);
        }
    }

    private ConcretePickupClassifier() {}

    public static long bagDeltaSum(Map<String, Long> beforeByBag, Map<String, Long> afterByBag) {
        if (beforeByBag == null || afterByBag == null) {
            return Long.MIN_VALUE;
        }
        long sum = 0;
        for (Map.Entry<String, Long> e : afterByBag.entrySet()) {
            Long before = beforeByBag.get(e.getKey());
            if (before == null || e.getValue() == null) {
                return Long.MIN_VALUE;
            }
            sum += e.getValue() - before;
        }
        // Bags present before but absent after are also a mismatch unless both are empty maps.
        for (String key : beforeByBag.keySet()) {
            if (!afterByBag.containsKey(key)) {
                return Long.MIN_VALUE;
            }
        }
        return sum;
    }

    public static List<BagDelta> bagDeltas(Map<String, Long> beforeByBag, Map<String, Long> afterByBag) {
        List<BagDelta> out = new ArrayList<>();
        if (beforeByBag == null || afterByBag == null) {
            return out;
        }
        for (Map.Entry<String, Long> e : afterByBag.entrySet()) {
            Long before = beforeByBag.get(e.getKey());
            if (before != null && e.getValue() != null && e.getValue() != before) {
                out.add(new BagDelta(e.getKey(), before, e.getValue()));
            }
        }
        out.sort(java.util.Comparator.comparing(BagDelta::bagInstanceUuid));
        return List.copyOf(out);
    }

    /** Serializes {@code [{"bag_instance_uuid","before_count","after_count","delta"}]} deterministically. */
    public static String bagDeltasToJson(List<BagDelta> deltas) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (BagDelta d : deltas) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"bag_instance_uuid\":\"")
                    .append(escapeJson(d.bagInstanceUuid()))
                    .append("\",\"before_count\":")
                    .append(d.beforeCount())
                    .append(",\"after_count\":")
                    .append(d.afterCount())
                    .append(",\"delta\":")
                    .append(d.delta())
                    .append('}');
        }
        return sb.append(']').toString();
    }

    public static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    public record Decision(Channel channel, RecipientSaveState recipientSaveState, String bagDeltasJson, long bagDeltaSum) {}

    /**
     * Classifies one pickup observation.
     *
     * <ul>
     *   <li>Cancelled pickup proven by bag deltas summing to the entity delta →
     *       {@code BAG_OR_CANCELLED_CONSUME} + {@code EXTERNAL_ASYNC_STORE}.</li>
     *   <li>Cancelled pickup that cannot be proven (bag service unavailable or sum mismatch) →
     *       {@code ENTITY_REMOVED_UNKNOWN} (caller must quarantine {@code REVIEW_REQUIRED}).</li>
     *   <li>Non-cancelled pickup proven by the recipient {@code .dat} count increase →
     *       {@code VANILLA_INVENTORY} + {@code VERIFIED}.</li>
     *   <li>Allay/direct removal proven by PLUGIN removal cause + track PDC + owner {@code .dat}
     *       increase for exactly the delta → {@code ALLAY_OR_DIRECT_CONSUME} + {@code VERIFIED}.
     *       {@code Bukkit.getEntity(uuid) == null} alone is never sufficient.</li>
     * </ul>
     */
    public static Decision classifyPickup(
            boolean eventCancelled,
            int deltaCount,
            Map<String, Long> bagBefore,
            Map<String, Long> bagAfter,
            boolean bagServiceAvailable,
            long recipientDatDelta,
            boolean recipientDatVerified) {
        if (deltaCount <= 0) {
            return new Decision(Channel.ENTITY_REMOVED_UNKNOWN, RecipientSaveState.FAILED, null, 0);
        }
        if (eventCancelled) {
            if (!bagServiceAvailable || bagBefore == null || bagAfter == null) {
                return new Decision(Channel.ENTITY_REMOVED_UNKNOWN, RecipientSaveState.FAILED, null, 0);
            }
            long sum = bagDeltaSum(bagBefore, bagAfter);
            if (sum == deltaCount) {
                return new Decision(
                        Channel.BAG_OR_CANCELLED_CONSUME,
                        RecipientSaveState.EXTERNAL_ASYNC_STORE,
                        bagDeltasToJson(bagDeltas(bagBefore, bagAfter)),
                        sum);
            }
            return new Decision(Channel.ENTITY_REMOVED_UNKNOWN, RecipientSaveState.FAILED, null, sum);
        }
        if (recipientDatVerified && recipientDatDelta == deltaCount) {
            return new Decision(Channel.VANILLA_INVENTORY, RecipientSaveState.VERIFIED, null, 0);
        }
        return new Decision(Channel.ENTITY_REMOVED_UNKNOWN, RecipientSaveState.FAILED, null, 0);
    }

    public static Decision classifyAllayRemoval(
            boolean pluginCause,
            boolean trackPdcMatches,
            int deltaCount,
            long ownerDatDelta,
            boolean ownerDatVerified) {
        if (pluginCause && trackPdcMatches && deltaCount > 0 && ownerDatVerified && ownerDatDelta == deltaCount) {
            return new Decision(Channel.ALLAY_OR_DIRECT_CONSUME, RecipientSaveState.VERIFIED, null, 0);
        }
        return new Decision(Channel.ENTITY_REMOVED_UNKNOWN, RecipientSaveState.FAILED, null, 0);
    }

    /** Ordered per-bag copy for deterministic JSON (bag UUID string order). */
    public static Map<String, Long> sortedCopy(Map<String, Long> in) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (in != null) {
            in.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    public static UUID parseUuidOrNull(String s) {
        if (s == null) {
            return null;
        }
        try {
            return UUID.fromString(s.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
