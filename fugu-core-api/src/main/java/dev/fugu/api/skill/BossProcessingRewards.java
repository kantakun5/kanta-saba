package dev.fugu.api.skill;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java helper for boss-processing life XP (B-268 / B-251 §3.2.2):
 * refining, boss cooking, boss brewing and whetstone/reinforcement tool
 * crafting grant life-job XP only and no coins. The four frozen XP values
 * (2026-12-19 user confirmation) are 8 / 40 / 55 / 20 XP per unit, always
 * under source {@code fugu_life}, parent kind {@code boss_processing}
 * (3 components) and the single {@link LifeSkillService.RewardBranch#JOB_XP}
 * branch, so no coin payout, quest progress or rune XP can be granted
 * through this helper. The coin amount is therefore always 0.
 *
 * <p>Recording goes through the existing {@link LifeSkillService#recordActivity}
 * SPI only; no new SPI is introduced and no provider registers itself here.
 */
public final class BossProcessingRewards {

    /** Source id every boss-processing event is recorded under. */
    public static final String SOURCE_ID = "fugu_life";

    /** Canonical parent domain for boss-processing events. */
    public static final String PARENT_DOMAIN = "fugu_life";

    /** Canonical parent kind for boss-processing events (3 components). */
    public static final String PARENT_KIND = "boss_processing";

    /** Action key for refining (MINER, 8 XP each). */
    public static final String ACTION_BOSS_REFINE = "boss_refine";

    /** Action key for boss cooking (HARVESTER_CHEF, 40 XP each). */
    public static final String ACTION_BOSS_COOK = "boss_cook";

    /** Action key for boss brewing (ALCHEMIST, 55 XP each). */
    public static final String ACTION_BOSS_BREW = "boss_brew";

    /** Action key for whetstone / reinforcement tool crafting (BLACKSMITH, 20 XP each). */
    public static final String ACTION_BOSS_TOOL = "boss_tool";

    /** Frozen XP per refined residue. */
    public static final int BOSS_REFINE_XP = 8;

    /** Frozen XP per boss dish. */
    public static final int BOSS_COOK_XP = 40;

    /** Frozen XP per boss potion bottle. */
    public static final int BOSS_BREW_XP = 55;

    /** Frozen XP per whetstone / reinforcement tool. */
    public static final int BOSS_TOOL_XP = 20;

    /** The only reward branch boss processing may ever request. */
    public static final Set<LifeSkillService.RewardBranch> ELIGIBLE_BRANCHES =
            Set.of(LifeSkillService.RewardBranch.JOB_XP);

    private static final String REJECTED_CANONICAL_PARENT_ID = "fugu_life:boss_processing:v1:0";

    private static final List<Spec> SPECS = List.of(
            new Spec(ACTION_BOSS_REFINE, LifeSkillService.LifeJobKey.MINER, BOSS_REFINE_XP, 64),
            new Spec(ACTION_BOSS_COOK, LifeSkillService.LifeJobKey.HARVESTER_CHEF, BOSS_COOK_XP, 64),
            new Spec(ACTION_BOSS_BREW, LifeSkillService.LifeJobKey.ALCHEMIST, BOSS_BREW_XP, 3),
            new Spec(ACTION_BOSS_TOOL, LifeSkillService.LifeJobKey.BLACKSMITH, BOSS_TOOL_XP, 64));

    private BossProcessingRewards() {
    }

    /**
     * One boss-processing action: its action key, the life job receiving the
     * XP, the frozen XP per unit and the maximum count per recording event
     * (64 for refining / cooking / tools, 3 for brewing to match the existing
     * brewing maximum).
     */
    public record Spec(String actionKey, LifeSkillService.LifeJobKey job, int baseXp, int maxCount) {
        public Spec {
            Objects.requireNonNull(actionKey, "actionKey");
            Objects.requireNonNull(job, "job");
            if (actionKey.isBlank()) {
                throw new IllegalArgumentException("actionKey must not be blank");
            }
            if (baseXp < 1) {
                throw new IllegalArgumentException("baseXp must be >= 1: " + baseXp);
            }
            if (maxCount < 1) {
                throw new IllegalArgumentException("maxCount must be >= 1: " + maxCount);
            }
        }
    }

    /** Returns the spec for {@code actionKey}, or empty for null/blank/unknown keys. */
    public static Optional<Spec> find(String actionKey) {
        if (actionKey == null) {
            return Optional.empty();
        }
        for (Spec spec : SPECS) {
            if (spec.actionKey().equals(actionKey)) {
                return Optional.of(spec);
            }
        }
        return Optional.empty();
    }

    /** All four boss-processing specs in refine / cook / brew / tool order (immutable). */
    public static List<Spec> all() {
        return SPECS;
    }

    /**
     * Records one confirmed boss-processing completion through {@code service}
     * as a JOB_XP-only activity (coin reward 0). Each call uses a fresh random
     * nonce in the canonical parent {@code (worldId, playerId, nonce)} and in
     * the operation id {@code boss:<actionKey>:<playerId>:<nonce>}.
     *
     * <p>Contract: this method never throws. A null service, an unknown
     * action key, a null player / world / completion instant, a blank or
     * otherwise invalid world component, or a count outside
     * {@code 1..spec.maxCount} is safely rejected with a
     * {@link LifeSkillService.ActivityRecordStatus#REJECTED} result without
     * calling the service. Any runtime failure while building or recording
     * the event (including a misbehaving provider) is likewise caught and
     * reported as a safe {@code REJECTED} result, so an XP recording failure
     * never blocks the caller's crafting / cooking / brewing progress.
     * Results returned by the provider itself (accepted, duplicate,
     * {@code BRANCH_NOT_ELIGIBLE}, unconnected, ...) are passed through
     * unchanged.
     */
    public static LifeSkillService.ActivityRecordResult record(
            LifeSkillService service, String actionKey, UUID playerId, String worldId,
            int count, Instant completedAt) {
        Optional<Spec> found = find(actionKey);
        if (service == null || found.isEmpty() || playerId == null || completedAt == null) {
            return rejected("INVALID_EVENT_PAYLOAD", REJECTED_CANONICAL_PARENT_ID);
        }
        Spec spec = found.get();
        if (count < 1 || count > spec.maxCount()) {
            return rejected("INVALID_EVENT_PAYLOAD", REJECTED_CANONICAL_PARENT_ID);
        }
        if (worldId == null || worldId.isBlank()) {
            return rejected("INVALID_PARENT_ID", REJECTED_CANONICAL_PARENT_ID);
        }
        try {
            String nonce = UUID.randomUUID().toString();
            LifeSkillService.CanonicalParentId parent = new LifeSkillService.CanonicalParentId(
                    PARENT_DOMAIN, PARENT_KIND, List.of(worldId, playerId.toString(), nonce));
            String operationId = "boss:" + spec.actionKey() + ":" + playerId + ":" + nonce;
            String evidenceDigest = evidenceDigest(
                    playerId, spec.actionKey(), worldId, count, nonce, completedAt);
            LifeSkillService.LifeActivityEvent event = new LifeSkillService.LifeActivityEvent(
                    SOURCE_ID, operationId, parent, ELIGIBLE_BRANCHES, playerId, spec.job(),
                    spec.actionKey(), count, completedAt, 1, evidenceDigest);
            LifeSkillService.ActivityRecordResult result = service.recordActivity(event);
            if (result == null) {
                return rejected("INVALID_EVENT_PAYLOAD", parent.canonicalString());
            }
            return result;
        } catch (IllegalArgumentException invalid) {
            // e.g. a worldId that is not a valid canonical-parent component.
            return rejected("INVALID_PARENT_ID", REJECTED_CANONICAL_PARENT_ID);
        } catch (RuntimeException failure) {
            return rejected("INVALID_EVENT_PAYLOAD", REJECTED_CANONICAL_PARENT_ID);
        }
    }

    private static LifeSkillService.ActivityRecordResult rejected(
            String reasonCode, String canonicalParentId) {
        return new LifeSkillService.ActivityRecordResult(
                LifeSkillService.ActivityRecordStatus.REJECTED,
                reasonCode,
                canonicalParentId,
                Map.of(
                        LifeSkillService.RewardBranch.JOB_XP,
                        new LifeSkillService.BranchOutcome(
                                LifeSkillService.RewardBranch.JOB_XP,
                                LifeSkillService.BranchState.PENDING_NOT_APPLIED,
                                null)));
    }

    /**
     * Evidence digest for one boss-processing event: lowercase 64-char hex
     * SHA-256 of {@code boss_processing:v1:<playerId>:<actionKey>:<worldId>:<count>:<nonce>:<completedAt>}.
     */
    static String evidenceDigest(UUID playerId, String actionKey, String worldId, int count,
                                 String nonce, Instant completedAt) {
        String input = "boss_processing:v1:" + playerId + ":" + actionKey + ":" + worldId + ":"
                + count + ":" + nonce + ":" + completedAt;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
