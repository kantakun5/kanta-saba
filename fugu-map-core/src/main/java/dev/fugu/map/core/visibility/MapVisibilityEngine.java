package dev.fugu.map.core.visibility;

import java.util.Objects;
import java.util.Set;

/**
 * Server-authoritative visibility projection matrix (B-242a section 3.3).
 *
 * <ul>
 *   <li>Non-whitelisted world: everyone (including SELF) gets RESTRICTED_BADGE_ONLY, all allowances false.</li>
 *   <li>Invisible / spectator target: SELF gets FULL_DETAIL; SAME_PARTY and OTHER get HIDDEN
 *       (OPs included, party never bypasses).</li>
 *   <li>Whitelisted world, normally visible: SELF and SAME_PARTY always FULL_DETAIL (party bypass);
 *       OTHER follows the target setting: PUBLIC -&gt; FULL_DETAIL, APPROXIMATE -&gt; APPROXIMATE_CIRCLE
 *       (3D model / POV / backpack jukebox / navigation all forbidden for OTHER viewers),
 *       PARTY/HIDDEN -&gt; HIDDEN.</li>
 * </ul>
 */
public final class MapVisibilityEngine {
    private MapVisibilityEngine() {
    }

    /** Declaration order is the FMW1 visibilityOrdinal mapping (0..3). */
    public enum VisibilitySetting {
        PUBLIC,
        APPROXIMATE,
        PARTY,
        HIDDEN
    }

    public enum ViewerRelation {
        SELF,
        SAME_PARTY,
        OTHER
    }

    public enum DisplayLevel {
        FULL_DETAIL,
        APPROXIMATE_CIRCLE,
        RESTRICTED_BADGE_ONLY,
        HIDDEN
    }

    public record ProjectedActorView(DisplayLevel displayLevel, boolean allow3dModel, boolean allowPov,
            boolean allowBackpackJukebox, boolean allowNavigation) {
        public ProjectedActorView {
            Objects.requireNonNull(displayLevel, "displayLevel");
        }

        public static ProjectedActorView fullDetail() {
            return new ProjectedActorView(DisplayLevel.FULL_DETAIL, true, true, true, true);
        }

        public static ProjectedActorView approximateCircle() {
            // Navigation is forbidden too (B-242 section 3.5): a PUBLIC -&gt; APPROXIMATE
            // switch must therefore revoke an active POV/navigation via shouldRevoke*.
            return new ProjectedActorView(DisplayLevel.APPROXIMATE_CIRCLE, false, false, false, false);
        }

        public static ProjectedActorView restrictedBadgeOnly() {
            return new ProjectedActorView(DisplayLevel.RESTRICTED_BADGE_ONLY, false, false, false, false);
        }

        public static ProjectedActorView hidden() {
            return new ProjectedActorView(DisplayLevel.HIDDEN, false, false, false, false);
        }
    }

    public record Input(VisibilitySetting setting, ViewerRelation relation, boolean invisible, boolean spectator,
            String worldName, Set<String> mappedWorldsWhitelist) {
        public Input {
            Objects.requireNonNull(setting, "setting");
            Objects.requireNonNull(relation, "relation");
            // worldName / whitelist may be null: null is treated as "not whitelisted" (fail-closed).
        }
    }

    public static ProjectedActorView project(VisibilitySetting setting, ViewerRelation relation, boolean invisible,
            boolean spectator, String worldName, Set<String> mappedWorldsWhitelist) {
        return project(new Input(setting, relation, invisible, spectator, worldName, mappedWorldsWhitelist));
    }

    public static ProjectedActorView project(Input input) {
        Objects.requireNonNull(input, "input");
        Set<String> whitelist = input.mappedWorldsWhitelist();
        boolean whitelisted = input.worldName() != null && !input.worldName().isEmpty()
                && whitelist != null && whitelist.contains(input.worldName());
        if (!whitelisted) {
            return ProjectedActorView.restrictedBadgeOnly();
        }
        if (input.invisible() || input.spectator()) {
            return input.relation() == ViewerRelation.SELF
                    ? ProjectedActorView.fullDetail()
                    : ProjectedActorView.hidden();
        }
        return switch (input.relation()) {
            case SELF, SAME_PARTY -> ProjectedActorView.fullDetail();
            case OTHER -> switch (input.setting()) {
                case PUBLIC -> ProjectedActorView.fullDetail();
                case APPROXIMATE -> ProjectedActorView.approximateCircle();
                case PARTY, HIDDEN -> ProjectedActorView.hidden();
            };
        };
    }

    /**
     * True when a previously granted POV or navigation allowance disappears,
     * requiring immediate {@code pov_revoked} / navigation cancellation.
     */
    public static boolean shouldRevokeActivePovOrNav(ProjectedActorView before, ProjectedActorView after) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        boolean povRevoked = before.allowPov() && !after.allowPov();
        boolean navRevoked = before.allowNavigation() && !after.allowNavigation();
        return povRevoked || navRevoked;
    }
}
