package dev.fugu.companion.client.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.AlbumTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.DiscoverTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.EqualizerTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Layout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.LeftDockLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.LibraryTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.SyncSettingsTabLayout;
import java.util.List;
import org.junit.jupiter.api.Test;

class JukeboxLayoutMathTest {
    private static final int[][] TEST_SCREENS = {
        {854, 480}, // 1708x960 @2
        {640, 360}, // 1280x720 @2 and 1920x1080 @3
        {427, 240}, // 854x480 @2
        {380, 240}, // 760x480 @2
        {320, 240}, // tiny fallback
        {320, 200}  // cramped fallback
    };

    @Test
    void baseline640x360MatchesPlanCDimensions() {
        Layout layout = JukeboxLayoutMath.compute(640, 360);
        assertEquals(442, layout.panel().width());
        assertEquals(256, layout.panel().height());
        assertEquals(134, layout.leftDock().width());
        assertEquals(256, layout.leftDock().height());
        assertEquals(4, layout.gap());
        assertEquals(304, layout.rightTray().width());
        assertEquals(256, layout.rightTray().height());
        assertEquals(layout.leftDock().right() + 4, layout.rightTray().x());
        assertEquals(72, layout.left().coverStageRect().width());
        assertEquals(72, layout.left().coverStageRect().height());
        assertEquals(16, layout.left().headerRect().height());
    }

    @Test
    void containersTabsAndLeftDockHaveZeroOverlapAcrossAllResolutions() {
        for (int[] s : TEST_SCREENS) {
            Layout layout = JukeboxLayoutMath.compute(s[0], s[1]);
            Rect screen = layout.screen();
            assertTrue(screen.containsRect(layout.panel()));
            assertTrue(screen.containsRect(layout.leftDock()));
            assertTrue(screen.containsRect(layout.rightTray()));
            assertTrue(screen.containsRect(layout.tabBar()));
            assertTrue(screen.containsRect(layout.contentRect()));
            assertFalse(layout.leftDock().intersects(layout.rightTray()));
            assertEquals(layout.rightTray().y(), layout.tabBar().bottom());
            assertEquals(5, layout.tabs().size());
            assertAllContainedAndDisjoint(layout.tabBar(), layout.tabs());

            Rect backBtn = layout.backToMenuButton();
            assertFalse(backBtn.isEmpty());
            assertTrue(screen.containsRect(backBtn));
            assertFalse(backBtn.intersects(layout.leftDock()));
            assertFalse(backBtn.intersects(layout.rightTray()));
            assertFalse(backBtn.intersects(layout.tabBar()));
            for (Rect tab : layout.tabs()) {
                assertFalse(backBtn.intersects(tab));
            }

            LeftDockLayout left = layout.left();
            List<Rect> leftRegions = List.of(
                    left.headerRect(),
                    left.coverStageRect(),
                    left.infoCardRect(),
                    left.vizWellRect(),
                    left.transportRect());
            assertAllContainedAndDisjoint(left.container(), leftRegions);
            assertEquals(left.coverStageRect().width(), left.coverStageRect().height());

            List<Rect> vizBars = left.vizBarRects(JukeboxLayoutMath.VIZ_BAR_COUNT);
            assertEquals(JukeboxLayoutMath.VIZ_BAR_COUNT, vizBars.size());
            assertAllContainedAndDisjoint(left.vizWellRect(), vizBars);

            assertEquals(4, left.transportButtons().size());
            List<Rect> transportAll = new java.util.ArrayList<>(left.transportButtons());
            transportAll.add(left.syncStopButton());
            assertAllContainedAndDisjoint(left.transportRect(), transportAll);
        }
    }

    @Test
    void libraryAndAlbumTabsFitInsideContentRectWithNoOverlap() {
        for (int[] s : TEST_SCREENS) {
            Layout layout = JukeboxLayoutMath.compute(s[0], s[1]);
            Rect content = layout.contentRect();

            LibraryTabLayout lib = layout.library();
            assertAllContainedAndDisjoint(
                    content,
                    List.of(
                            lib.urlBox(),
                            lib.addSingleBtn(),
                            lib.addPlaylistBtn(),
                            lib.statusStrip(),
                            lib.trackListWell(),
                            lib.pageFooter()));
            assertAllContainedAndDisjoint(
                    lib.pageFooter(),
                    List.of(lib.prevPageBtn(), lib.pageLabelRect(), lib.nextPageBtn()));
            List<Rect> rows = lib.trackRows(5);
            assertFalse(rows.isEmpty());
            assertAllContainedAndDisjoint(lib.trackListWell(), rows);

            AlbumTabLayout album = layout.album();
            assertAllContainedAndDisjoint(
                    content,
                    List.of(
                            album.albumNameBox(),
                            album.createBtn(),
                            album.renameBtn(),
                            album.addTrackToggleBtn(),
                            album.albumListWell(),
                            album.albumTracksWell()));
            assertTrue(album.albumListWell().right() < album.albumTracksWell().x());
            assertAllContainedAndDisjoint(album.albumListWell(), album.albumRows(4));
            assertAllContainedAndDisjoint(album.albumTracksWell(), album.albumTrackRows(4));
        }
    }

    @Test
    void equalizerTabDisplaysAll8PresetsSeparatesPreAnd10BandsAcrossResolutions() {
        for (int[] s : TEST_SCREENS) {
            Layout layout = JukeboxLayoutMath.compute(s[0], s[1]);
            Rect content = layout.contentRect();
            EqualizerTabLayout eq = layout.equalizer();

            assertAllContainedAndDisjoint(
                    content,
                    List.of(
                            eq.presetGrid(),
                            eq.modeToggleRow(),
                            eq.profileRenameRow(),
                            eq.eqWell(),
                            eq.bandDetailBar()));

            // All 8 default presets visible in 2x4 grid without pagination
            assertEquals(8, eq.presetButtons().size());
            assertAllContainedAndDisjoint(eq.presetGrid(), eq.presetButtons());
            assertEquals(eq.presetButtons().get(0).y(), eq.presetButtons().get(3).y());
            assertTrue(eq.presetButtons().get(4).y() > eq.presetButtons().get(0).bottom());

            assertEquals(3, eq.modeButtons().size());
            assertAllContainedAndDisjoint(eq.modeToggleRow(), eq.modeButtons());

            assertAllContainedAndDisjoint(
                    eq.profileRenameRow(),
                    List.of(eq.profileNameBox(), eq.profileRenameBtn(), eq.profileResetBtn()));

            // PRE (-6..+6dB) strictly separated from 10 bands (-12..+12dB)
            assertAllContainedAndDisjoint(eq.eqWell(), List.of(eq.preampAreaRect(), eq.bandsAreaRect()));
            assertTrue(eq.preampAreaRect().right() < eq.bandsAreaRect().x());
            assertTrue(eq.preampAreaRect().containsRect(eq.preampSliderTrack()));
            assertFalse(eq.preampSliderTrack().isEmpty());

            assertEquals(10, eq.bandColumns().size());
            assertAllContainedAndDisjoint(eq.bandsAreaRect(), eq.bandColumns());

            assertAllContainedAndDisjoint(
                    eq.bandDetailBar(),
                    List.of(eq.bandInfoRect(), eq.qMinusBtn(), eq.qPlusBtn(), eq.filterTypeBtn()));
        }
    }

    @Test
    void discoverTabSearchAndSubscriptionSubModesFitWithoutOverlap() {
        for (int[] s : TEST_SCREENS) {
            Layout layout = JukeboxLayoutMath.compute(s[0], s[1]);
            Rect content = layout.contentRect();
            DiscoverTabLayout d = layout.discover();

            // Mode switch row
            assertAllContainedAndDisjoint(d.modeRow(), List.of(d.modeSearchBtn(), d.modeSubsBtn()));

            // Search sub-mode regions
            assertAllContainedAndDisjoint(
                    content,
                    List.of(
                            d.modeRow(),
                            d.sourceRow(),
                            d.searchBox(),
                            d.searchBtn(),
                            d.searchStatusStrip(),
                            d.resultsWell()));
            assertEquals(3, d.sourceButtons().size());
            assertAllContainedAndDisjoint(d.sourceRow(), d.sourceButtons());
            List<Rect> searchRows = d.searchRows(5);
            assertFalse(searchRows.isEmpty());
            assertAllContainedAndDisjoint(d.resultsWell(), searchRows);
            for (Rect row : searchRows) {
                assertAllContainedAndDisjoint(row, List.of(d.rowAddButton(row), d.rowPlayButton(row)));
            }

            // Subscriptions sub-mode regions
            assertAllContainedAndDisjoint(
                    content,
                    List.of(d.modeRow(), d.providerRow(), d.authBar(), d.subActionRow(), d.subsListWell()));
            assertEquals(3, d.providerButtons().size());
            assertAllContainedAndDisjoint(d.providerRow(), d.providerButtons());
            assertAllContainedAndDisjoint(
                    d.authBar(), List.of(d.authStatusRect(), d.authPrimaryBtn(), d.authSecondaryBtn()));
            assertAllContainedAndDisjoint(d.subActionRow(), List.of(d.subInputBox(), d.subActionBtn()));
            assertAllContainedAndDisjoint(
                    d.subActionRow(),
                    List.of(d.backToPlaylistsBtn(), d.playlistTitleRect(), d.importAllBtn()));
            List<Rect> subsRows = d.subsRows(5, 13);
            assertFalse(subsRows.isEmpty());
            assertAllContainedAndDisjoint(d.subsBodyRect(13), subsRows);
            assertAllContainedAndDisjoint(d.subsListWell(), subsRows);
            for (Rect row : subsRows) {
                assertAllContainedAndDisjoint(row, List.of(d.rowAddButton(row), d.rowPlayButton(row)));
            }
        }
    }

    @Test
    void syncSettingsTabAndRowActionsFitWithoutOverlap() {
        for (int[] s : TEST_SCREENS) {
            Layout layout = JukeboxLayoutMath.compute(s[0], s[1]);
            Rect content = layout.contentRect();
            SyncSettingsTabLayout sync = layout.syncSettings();

            assertAllContainedAndDisjoint(
                    content,
                    List.of(
                            sync.volumeOwnSlider(),
                            sync.volumeOthersSlider(),
                            sync.togglesRow(),
                            sync.syncListWell()));
            assertAllContainedAndDisjoint(
                    sync.togglesRow(),
                    List.of(
                            sync.headbangToggleBtn(),
                            sync.syncAllowToggleBtn(),
                            sync.backpackStatusRect(),
                            sync.hudEditBtn()));
            if (s[0] >= 640) {
                assertTrue(sync.headbangToggleBtn().width() >= 56);
                assertTrue(sync.syncAllowToggleBtn().width() >= 56);
                assertTrue(sync.backpackStatusRect().width() >= 56);
                assertTrue(sync.hudEditBtn().width() >= 56);
            }

            List<Rect> rows = sync.syncRows(4);
            assertFalse(rows.isEmpty());
            assertAllContainedAndDisjoint(sync.syncListWell(), rows);
            for (Rect row : rows) {
                assertAllContainedAndDisjoint(
                        row,
                        List.of(sync.syncActionButton(row), sync.grabButton(row), sync.grabPlayButton(row)));
            }
        }
    }

    private static void assertAllContainedAndDisjoint(Rect parent, List<Rect> children) {
        for (int i = 0; i < children.size(); i++) {
            Rect a = children.get(i);
            assertFalse(a.isEmpty(), "Child " + i + " must have positive width & height: " + a);
            assertTrue(parent.containsRect(a), "Parent " + parent + " must contain " + a);
            for (int j = i + 1; j < children.size(); j++) {
                Rect b = children.get(j);
                assertFalse(a.intersects(b), "Rects must not overlap: " + a + " vs " + b);
            }
        }
    }
}
