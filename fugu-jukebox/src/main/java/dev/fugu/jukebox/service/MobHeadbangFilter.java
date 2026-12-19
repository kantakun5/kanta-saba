package dev.fugu.jukebox.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure deny-by-default eligibility filter, per-session/global tick cap enforcer,
 * and safe grounded micro-hop guard for Mob Headbang (JB-11 [P1]).
 */
public final class MobHeadbangFilter {
    public static final int DEFAULT_PER_SESSION_CAP = 32;
    public static final int DEFAULT_GLOBAL_TICK_CAP = 64;
    public static final int DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK = 256;
    public static final double DEFAULT_RADIUS = 24.0;
    public static final double SAFE_HOP_VELOCITY_Y = 0.18;
    public static final double MAX_VERTICAL_SPEED_FOR_HOP = 0.05;

    private static final Set<String> DENIED_PDC_TOKENS = Set.of(
            "fugu-raid", "fugu_raid",
            "fugu-rpg", "fugu_rpg",
            "fugu-villager-bridge", "fugu_villager_bridge",
            "fugu-mob-bridge", "fugu_mob_bridge",
            "citizens", "npc"
    );

    private static final Set<String> DENIED_TAG_SUBSTRINGS = Set.of(
            "raid", "boss", "npc", "trader", "fugu_raid", "fugu_rpg", "fugu_villager"
    );

    private static final Set<String> DENIED_ENTITY_TYPES = Set.of(
            "PLAYER", "ENDER_DRAGON", "WITHER", "WARDEN", "ELDER_GUARDIAN", "ARMOR_STAND"
    );

    public record MobCandidate(
            UUID entityId,
            String entityTypeName,
            boolean isBossInterface,
            boolean alive,
            boolean valid,
            boolean invulnerable,
            boolean hasAi,
            boolean silent,
            boolean leashed,
            boolean insideVehicle,
            boolean hasPassengers,
            boolean sleeping,
            boolean tamed,
            boolean sittingTameable,
            boolean villagerOrTraderWithCustomName,
            Set<String> pdcKeysAndNamespaces,
            Set<String> scoreboardTags,
            double distanceSq
    ) {
        public MobCandidate(
                UUID entityId,
                String entityTypeName,
                boolean isBossInterface,
                boolean alive,
                boolean valid,
                boolean invulnerable,
                boolean hasAi,
                boolean silent,
                boolean leashed,
                boolean insideVehicle,
                boolean hasPassengers,
                boolean sleeping,
                boolean sittingTameable,
                boolean villagerOrTraderWithCustomName,
                Set<String> pdcKeysAndNamespaces,
                Set<String> scoreboardTags,
                double distanceSq
        ) {
            this(
                    entityId, entityTypeName, isBossInterface, alive, valid, invulnerable, hasAi,
                    silent, leashed, insideVehicle, hasPassengers, sleeping,
                    sittingTameable, sittingTameable, villagerOrTraderWithCustomName,
                    pdcKeysAndNamespaces, scoreboardTags, distanceSq
            );
        }
    }

    public record SessionCandidates(String sessionId, List<MobCandidate> candidates) {
    }

    /**
     * Relaxation options (B-260). {@code DEFAULT} is the strict legacy
     * behaviour (no relaxation); a null options reference passed to any
     * static method here is normalized to {@code DEFAULT} at method entry.
     * Group ON/OFF is deliberately not part of this record; see
     * {@link #isGroupEnabled(MobCandidate, Set)}.
     */
    public record EligibilityOptions(boolean allowTamedPets, boolean allowNamedVillagers) {
        public static final EligibilityOptions DEFAULT = new EligibilityOptions(false, false);
    }

    private MobHeadbangFilter() {
    }

    /** Legacy strict entry point: delegates to {@link #isEligible(MobCandidate, EligibilityOptions)} with DEFAULT. */
    public static boolean isEligible(MobCandidate c) {
        return isEligible(c, EligibilityOptions.DEFAULT);
    }

    public static boolean isEligible(MobCandidate c, EligibilityOptions options) {
        if (options == null) {
            options = EligibilityOptions.DEFAULT;
        }
        if (c == null || c.entityId() == null) {
            return false;
        }
        if (!c.alive() || !c.valid()) {
            return false;
        }
        if (c.isBossInterface()
                || c.invulnerable()
                || !c.hasAi()
                || c.silent()
                || c.leashed()
                || c.insideVehicle()
                || c.hasPassengers()
                || c.sleeping()
                || c.sittingTameable()) {
            return false;
        }
        // Relaxable conditions (B-260): only these two may be lifted by options.
        // Sitting, PDC tokens, scoreboard tags, and denied entity types above/below
        // still take precedence when the relaxation is enabled.
        if (c.tamed() && !options.allowTamedPets()) {
            return false;
        }
        if (c.villagerOrTraderWithCustomName() && !options.allowNamedVillagers()) {
            return false;
        }
        if (c.entityTypeName() != null) {
            String upper = c.entityTypeName().toUpperCase(Locale.ROOT);
            if (DENIED_ENTITY_TYPES.contains(upper)) {
                return false;
            }
        }
        if (c.pdcKeysAndNamespaces() != null) {
            for (String raw : c.pdcKeysAndNamespaces()) {
                if (raw == null) continue;
                String lower = raw.toLowerCase(Locale.ROOT);
                for (String token : DENIED_PDC_TOKENS) {
                    if (lower.contains(token)) {
                        return false;
                    }
                }
            }
        }
        if (c.scoreboardTags() != null) {
            for (String raw : c.scoreboardTags()) {
                if (raw == null) continue;
                String lower = raw.toLowerCase(Locale.ROOT);
                for (String token : DENIED_TAG_SUBSTRINGS) {
                    if (lower.contains(token)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Safe micro-hop guard: ONLY hop when firmly grounded, headroom above is passable,
     * and current vertical velocity is near zero (guarantees zero fall damage and never alters fallDistance).
     */
    public static boolean canSafeMicroHop(boolean onGround, boolean blockAbovePassable, double currentVelY) {
        if (!onGround || !blockAbovePassable || !Double.isFinite(currentVelY)) {
            return false;
        }
        return Math.abs(currentVelY) < MAX_VERTICAL_SPEED_FOR_HOP;
    }

    /**
     * Selects eligible mob UUIDs per session enforcing nearest-first ordering,
     * per-session cap (32), global tick cap (64), and deduplication across overlapping sessions.
     */
    public static Map<String, List<UUID>> selectForTick(
            List<SessionCandidates> sessions,
            int perSessionCap,
            int globalTickCap
    ) {
        return selectForTick(sessions, perSessionCap, globalTickCap, DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK);
    }

    /**
     * Group gate for 20Hz revalidation (B-260): {@code c == null} is false,
     * a null {@code enabledGroups} means all 8 groups are enabled (legacy
     * compatibility), and an empty set disables every candidate
     * (fail-closed). Unknown types classify as DEFAULT.
     */
    public static boolean isGroupEnabled(MobCandidate c, Set<MobHeadbangChoreography.MobGroup> enabledGroups) {
        if (c == null) {
            return false;
        }
        if (enabledGroups == null) {
            return true;
        }
        if (enabledGroups.isEmpty()) {
            return false;
        }
        return enabledGroups.contains(MobHeadbangChoreography.classify(c.entityTypeName()));
    }

    /**
     * Selects eligible mob UUIDs per session enforcing nearest-first ordering,
     * per-session cap (32), global tick cap (64), per-tick scanned-entity cap (256),
     * and deduplication across overlapping sessions (JB-11 / JB-29).
     * Legacy overload: delegates with DEFAULT options and all groups enabled.
     */
    public static Map<String, List<UUID>> selectForTick(
            List<SessionCandidates> sessions,
            int perSessionCap,
            int globalTickCap,
            int maxScannedEntitiesPerTick
    ) {
        return selectForTick(sessions, perSessionCap, globalTickCap, maxScannedEntitiesPerTick,
                EligibilityOptions.DEFAULT, null);
    }

    /**
     * Full overload (B-260): applies {@link EligibilityOptions} and the
     * group ON/OFF gate. Null options normalize to DEFAULT; a null
     * {@code enabledGroups} enables all 8 groups, an empty set excludes all
     * candidates. Scan counting happens after deduplication and before both
     * eligibility and group checks, so group-excluded candidates still
     * consume the scan budget. Distance ties keep input order (stable sort).
     */
    public static Map<String, List<UUID>> selectForTick(
            List<SessionCandidates> sessions,
            int perSessionCap,
            int globalTickCap,
            int maxScannedEntitiesPerTick,
            EligibilityOptions options,
            Set<MobHeadbangChoreography.MobGroup> enabledGroups
    ) {
        if (options == null) {
            options = EligibilityOptions.DEFAULT;
        }
        Objects.requireNonNull(sessions, "sessions");
        int sCap = Math.max(1, perSessionCap);
        int gCap = Math.max(1, globalTickCap);
        int scanCap = Math.max(1, maxScannedEntitiesPerTick);
        Map<String, List<UUID>> selectedBySession = new LinkedHashMap<>();
        Set<UUID> scannedEntities = new HashSet<>();
        Set<UUID> globalSelected = new HashSet<>();
        int scannedCount = 0;
        int globalCount = 0;

        for (SessionCandidates sc : sessions) {
            if (globalCount >= gCap || scannedCount >= scanCap) {
                break;
            }
            if (sc == null || sc.candidates() == null || sc.candidates().isEmpty()) {
                continue;
            }
            List<MobCandidate> eligible = new ArrayList<>();
            for (MobCandidate c : sc.candidates()) {
                if (scannedCount >= scanCap) {
                    break;
                }
                if (c == null || c.entityId() == null) {
                    continue;
                }
                if (!scannedEntities.add(c.entityId())) {
                    continue;
                }
                scannedCount++;
                if (isEligible(c, options) && isGroupEnabled(c, enabledGroups)) {
                    eligible.add(c);
                }
            }
            eligible.sort(Comparator.comparingDouble(MobCandidate::distanceSq));
            List<UUID> picked = new ArrayList<>();
            for (MobCandidate c : eligible) {
                if (picked.size() >= sCap || globalCount >= gCap) {
                    break;
                }
                if (globalSelected.add(c.entityId())) {
                    picked.add(c.entityId());
                    globalCount++;
                }
            }
            if (!picked.isEmpty()) {
                selectedBySession.put(sc.sessionId(), picked);
            }
        }
        return selectedBySession;
    }
}
