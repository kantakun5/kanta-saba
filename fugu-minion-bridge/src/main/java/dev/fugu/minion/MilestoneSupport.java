package dev.fugu.minion;

import dev.fugu.api.skill.LifeSkillService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/** Frozen milestone rules (B-302 §3.2/R4-B/R5-B): explicit display-name → Ax type-id map, payload, keys. */
final class MilestoneSupport {
    private MilestoneSupport() {}

    static final String ENTITLEMENT_TYPE = "minion_reward";
    static final String PAYLOAD_ID = "fugu:minion_reward";

    private static final Map<String, String> DISPLAY_TO_ID =
            Map.ofEntries(
                    Map.entry("Miner", "miner"),
                    Map.entry("Lumberjack", "lumber"),
                    Map.entry("Farmer", "farmer"),
                    Map.entry("Fisher", "fisher"),
                    Map.entry("Crafter", "crafter"),
                    Map.entry("Collector", "collector"),
                    Map.entry("Slayer", "slayer"));

    static final Set<String> ALLOWED_IDS = Set.copyOf(DISPLAY_TO_ID.values());

    static Optional<String> idForDisplay(String displayName) {
        return displayName == null ? Optional.empty() : Optional.ofNullable(DISPLAY_TO_ID.get(displayName));
    }

    static Optional<String> displayForId(String typeId) {
        if (typeId == null) {
            return Optional.empty();
        }
        for (Map.Entry<String, String> e : DISPLAY_TO_ID.entrySet()) {
            if (e.getValue().equals(typeId)) {
                return Optional.of(e.getKey());
            }
        }
        return Optional.empty();
    }

    static boolean isAllowedId(String typeId) {
        return typeId != null && ALLOWED_IDS.contains(typeId);
    }

    static String rewardKey(UUID owner, int stage) {
        if (owner == null || stage < 1 || stage > 10) {
            throw new IllegalArgumentException("stage must be 1..10");
        }
        return "minion-milestone-v1-" + owner + "-" + stage;
    }

    /** Achievement = floor(min(7 job levels) / 10), clamped 0..10; empty when any level is unknown. */
    static OptionalInt achievementFromLevels(Map<LifeSkillService.LifeJobKey, Integer> levels) {
        if (levels == null || levels.size() != LifeSkillService.LifeJobKey.values().length) {
            return OptionalInt.empty();
        }
        int min = Integer.MAX_VALUE;
        for (LifeSkillService.LifeJobKey job : LifeSkillService.LifeJobKey.values()) {
            Integer level = levels.get(job);
            if (level == null || level < 1 || level > 100) {
                return OptionalInt.empty();
            }
            min = Math.min(min, level);
        }
        return OptionalInt.of(Math.max(0, Math.min(10, min / 10)));
    }

    static OptionalInt achievementFromProfile(LifeSkillService.LifeProfileSnapshot profile, UUID owner) {
        if (profile == null || owner == null || !owner.equals(profile.playerId())) {
            return OptionalInt.empty();
        }
        return achievementFromLevels(profile.levels());
    }

    /** Fixed payload schema; Core {@code EntitlementItemPayload} ignores unknown fields and uses item_b64. */
    static String buildPayload(String typeId, String itemB64, String itemSha256) {
        return new JsonMini.Obj()
                .put("id", PAYLOAD_ID)
                .putLong("count", 1L)
                .put("item_b64", itemB64)
                .put("minion_type", typeId)
                .put("item_sha256", itemSha256)
                .build();
    }

    static String payloadField(String payloadJson, String field) {
        return payloadJson == null ? null : JsonMini.extractString(payloadJson, field);
    }

    static Map<String, String> displayOptions() {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        out.put("Miner", "miner");
        out.put("Lumberjack", "lumber");
        out.put("Farmer", "farmer");
        out.put("Fisher", "fisher");
        out.put("Crafter", "crafter");
        out.put("Collector", "collector");
        out.put("Slayer", "slayer");
        return out;
    }
}
