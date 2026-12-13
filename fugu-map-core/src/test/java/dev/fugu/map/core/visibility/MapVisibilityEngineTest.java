package dev.fugu.map.core.visibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.visibility.MapVisibilityEngine.DisplayLevel;
import dev.fugu.map.core.visibility.MapVisibilityEngine.ProjectedActorView;
import dev.fugu.map.core.visibility.MapVisibilityEngine.ViewerRelation;
import dev.fugu.map.core.visibility.MapVisibilityEngine.VisibilitySetting;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MapVisibilityEngineTest {
    private static final Set<String> WHITELIST = Set.of("world", "world_nether", "world_the_end");

    private static ProjectedActorView project(VisibilitySetting s, ViewerRelation r, boolean inv,
            boolean spec, String world) {
        return MapVisibilityEngine.project(s, r, inv, spec, world, WHITELIST);
    }

    private static void assertAllFalse(ProjectedActorView v) {
        assertFalse(v.allow3dModel());
        assertFalse(v.allowPov());
        assertFalse(v.allowBackpackJukebox());
        assertFalse(v.allowNavigation());
    }

    private static void assertFull(ProjectedActorView v) {
        assertEquals(DisplayLevel.FULL_DETAIL, v.displayLevel());
        assertTrue(v.allow3dModel());
        assertTrue(v.allowPov());
        assertTrue(v.allowBackpackJukebox());
        assertTrue(v.allowNavigation());
    }

    @Test
    void visibilitySettingOrdinalMatchesFmw1() {
        assertEquals(0, VisibilitySetting.PUBLIC.ordinal());
        assertEquals(1, VisibilitySetting.APPROXIMATE.ordinal());
        assertEquals(2, VisibilitySetting.PARTY.ordinal());
        assertEquals(3, VisibilitySetting.HIDDEN.ordinal());
    }

    @Test
    void nonWhitelistedWorldRestrictsEveryoneIncludingSelf() {
        for (VisibilitySetting s : VisibilitySetting.values()) {
            for (ViewerRelation r : ViewerRelation.values()) {
                for (boolean inv : new boolean[] { false, true }) {
                    ProjectedActorView v = project(s, r, inv, false, "fugu_raid");
                    assertEquals(DisplayLevel.RESTRICTED_BADGE_ONLY, v.displayLevel(), s + "/" + r + "/inv=" + inv);
                    assertAllFalse(v);
                }
            }
        }
        // Even a spectator SELF view in a restricted world is badge-only.
        ProjectedActorView v = project(VisibilitySetting.PUBLIC, ViewerRelation.SELF, false, true,
                "fugu_hunt_arena");
        assertEquals(DisplayLevel.RESTRICTED_BADGE_ONLY, v.displayLevel());
        assertAllFalse(v);
    }

    @Test
    void nullAndEmptyWhitelistFailClosed() {
        assertEquals(DisplayLevel.RESTRICTED_BADGE_ONLY, MapVisibilityEngine.project(
                VisibilitySetting.PUBLIC, ViewerRelation.SELF, false, false, null, WHITELIST).displayLevel());
        assertEquals(DisplayLevel.RESTRICTED_BADGE_ONLY, MapVisibilityEngine.project(
                VisibilitySetting.PUBLIC, ViewerRelation.SELF, false, false, "world", null).displayLevel());
        assertEquals(DisplayLevel.RESTRICTED_BADGE_ONLY, MapVisibilityEngine.project(
                VisibilitySetting.PUBLIC, ViewerRelation.SELF, false, false, "world", Set.of()).displayLevel());
        assertEquals(DisplayLevel.RESTRICTED_BADGE_ONLY, MapVisibilityEngine.project(
                VisibilitySetting.PUBLIC, ViewerRelation.SELF, false, false, "", WHITELIST).displayLevel());
    }

    @Test
    void invisibleOrSpectatorHidesFromEveryoneExceptSelf() {
        for (boolean[] flags : new boolean[][] { { true, false }, { false, true }, { true, true } }) {
            for (VisibilitySetting s : VisibilitySetting.values()) {
                assertFull(project(s, ViewerRelation.SELF, flags[0], flags[1], "world"));
                ProjectedActorView party = project(s, ViewerRelation.SAME_PARTY, flags[0], flags[1], "world");
                assertEquals(DisplayLevel.HIDDEN, party.displayLevel());
                assertAllFalse(party);
                ProjectedActorView other = project(s, ViewerRelation.OTHER, flags[0], flags[1], "world");
                assertEquals(DisplayLevel.HIDDEN, other.displayLevel());
                assertAllFalse(other);
            }
        }
    }

    @Test
    void allowedWorldSelfAndPartyAlwaysFullDetail() {
        for (VisibilitySetting s : VisibilitySetting.values()) {
            assertFull(project(s, ViewerRelation.SELF, false, false, "world"));
            assertFull(project(s, ViewerRelation.SAME_PARTY, false, false, "world"));
            assertFull(project(s, ViewerRelation.SAME_PARTY, false, false, "world_nether"));
        }
    }

    @Test
    void allowedWorldOtherFollowsSetting() {
        assertFull(project(VisibilitySetting.PUBLIC, ViewerRelation.OTHER, false, false, "world"));

        ProjectedActorView approx = project(VisibilitySetting.APPROXIMATE, ViewerRelation.OTHER, false, false,
                "world");
        assertEquals(DisplayLevel.APPROXIMATE_CIRCLE, approx.displayLevel());
        assertFalse(approx.allow3dModel());
        assertFalse(approx.allowPov());
        assertFalse(approx.allowBackpackJukebox());
        // P0-2 regression: APPROXIMATE x OTHER must not carry navigation either,
        // so a PUBLIC -> APPROXIMATE switch revokes an active navigation.
        assertFalse(approx.allowNavigation());

        for (VisibilitySetting s : new VisibilitySetting[] { VisibilitySetting.PARTY, VisibilitySetting.HIDDEN }) {
            ProjectedActorView v = project(s, ViewerRelation.OTHER, false, false, "world");
            assertEquals(DisplayLevel.HIDDEN, v.displayLevel(), s.name());
            assertAllFalse(v);
        }
    }

    @Test
    void shouldRevokeActivePovOrNav() {
        ProjectedActorView full = ProjectedActorView.fullDetail();
        ProjectedActorView approx = ProjectedActorView.approximateCircle();
        ProjectedActorView hidden = ProjectedActorView.hidden();
        ProjectedActorView restricted = ProjectedActorView.restrictedBadgeOnly();

        assertTrue(MapVisibilityEngine.shouldRevokeActivePovOrNav(full, hidden));
        assertTrue(MapVisibilityEngine.shouldRevokeActivePovOrNav(full, approx)); // POV and NAV lost
        assertFalse(MapVisibilityEngine.shouldRevokeActivePovOrNav(approx, hidden)); // nothing was granted
        assertTrue(MapVisibilityEngine.shouldRevokeActivePovOrNav(full, restricted));
        assertFalse(MapVisibilityEngine.shouldRevokeActivePovOrNav(full, full));
        assertFalse(MapVisibilityEngine.shouldRevokeActivePovOrNav(approx, approx));
        assertFalse(MapVisibilityEngine.shouldRevokeActivePovOrNav(hidden, full)); // gaining access never revokes
        assertFalse(MapVisibilityEngine.shouldRevokeActivePovOrNav(hidden, hidden));
        // P0-2 regression: PUBLIC -> APPROXIMATE for OTHER revokes active POV/navigation.
        ProjectedActorView pubOther = project(VisibilitySetting.PUBLIC, ViewerRelation.OTHER, false, false, "world");
        ProjectedActorView approxOther = project(VisibilitySetting.APPROXIMATE, ViewerRelation.OTHER, false, false,
                "world");
        assertTrue(MapVisibilityEngine.shouldRevokeActivePovOrNav(pubOther, approxOther));
        assertFalse(approxOther.allowNavigation());
        // End-to-end: PUBLIC->HIDDEN switch for OTHER revokes; party departure simulation.
        ProjectedActorView before = project(VisibilitySetting.HIDDEN, ViewerRelation.SAME_PARTY, false, false, "world");
        ProjectedActorView after = project(VisibilitySetting.HIDDEN, ViewerRelation.OTHER, false, false, "world");
        assertTrue(MapVisibilityEngine.shouldRevokeActivePovOrNav(before, after));
    }
}
