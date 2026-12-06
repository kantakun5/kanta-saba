package dev.fugu.jukebox.store;

import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EqPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LibraryAndGrabTest {
    private static final String HASH_1 = "a".repeat(64);
    private static final String HASH_2 = "b".repeat(64);
    private static final String COVER_1 = "c".repeat(64);

    @Test
    void trackStoragePostImportAlbumEditsZeroSecondGrabAndSettingsPersistence(@TempDir Path tempDir) throws Exception {
        Path dataRoot = tempDir.resolve("data");
        Path mediaRoot = tempDir.resolve("media");
        LibraryStore store = new LibraryStore(dataRoot, mediaRoot, true);
        store.load();

        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        TrackMeta t1 = new TrackMeta("trk_1", HASH_1, COVER_1, "Night Drive", "Synth", 180_000L, "yt:1", "opus", "itunes-JP", 1000L);
        TrackMeta t2 = new TrackMeta("trk_2", HASH_2, "", "Sunrise", "Band", 210_000L, "yt:2", "opus", "yt-dlp-thumb", 1001L);
        store.addTrack(alice, t1);
        store.addTrack(alice, t2);

        // Post-import album CRUD: create -> add -> reorder -> rename -> remove
        Album album = store.createAlbum(alice, "Favorites", List.of("trk_1"));
        assertEquals(List.of("trk_1"), album.trackIds());
        assertEquals(COVER_1, album.coverHash());

        album = store.addTrackToAlbum(alice, album.albumId(), "trk_2");
        assertEquals(List.of("trk_1", "trk_2"), album.trackIds());

        album = store.reorderAlbumTrack(alice, album.albumId(), 1, 0);
        assertEquals(List.of("trk_2", "trk_1"), album.trackIds());

        album = store.renameAlbum(alice, album.albumId(), "Drive Mix");
        assertEquals("Drive Mix", album.name());

        album = store.removeTrackFromAlbum(alice, album.albumId(), "trk_2");
        assertEquals(List.of("trk_1"), album.trackIds());

        // 0-second hash-sharing grab from Alice to Bob (reuses exact audioHash & coverHash)
        TrackMeta grabbed = store.grabTrack(t1, bob);
        assertNotEquals(t1.trackId(), grabbed.trackId());
        assertEquals(HASH_1, grabbed.audioHash());
        assertEquals(COVER_1, grabbed.coverHash());
        assertEquals("Night Drive", grabbed.title());
        assertEquals(1, store.listTracks(bob).size());

        // Second grab of same audioHash deduplicates
        TrackMeta grabbedAgain = store.grabTrack(t1, bob);
        assertEquals(grabbed.trackId(), grabbedAgain.trackId());
        assertEquals(1, store.listTracks(bob).size());

        // Settings persistence (volumes, EQ COW, headbang)
        PlayerJukeboxSettings s = store.getSettings(alice);
        PlayerEqState nextEq = EqPolicy.selectOwnProfile(s.eq(), DefaultEqProfiles.BASS_BOOST.id());
        nextEq = EqPolicy.editOwnBand(nextEq, 0, 6.0, 0.707, nextEq.activeOwnProfile().bands().get(0).type());
        PlayerJukeboxSettings updated = new PlayerJukeboxSettings(0.85, 0.45, 5L, nextEq, false);
        store.updateSettings(alice, updated);
        store.flushDirtySettings();

        // Reload from disk and verify everything survived atomically
        LibraryStore reloaded = new LibraryStore(dataRoot, mediaRoot, true);
        reloaded.load();
        assertEquals(2, reloaded.listTracks(alice).size());
        assertEquals(1, reloaded.listAlbums(alice).size());
        assertEquals("Drive Mix", reloaded.listAlbums(alice).get(0).name());
        assertEquals(1, reloaded.listTracks(bob).size());
        assertEquals(HASH_1, reloaded.listTracks(bob).get(0).audioHash());

        PlayerJukeboxSettings reloadedSettings = reloaded.getSettings(alice);
        assertEquals(0.85, reloadedSettings.ownVolume(), 1e-6);
        assertEquals(0.45, reloadedSettings.othersVolume(), 1e-6);
        assertEquals(5L, reloadedSettings.volumeRevision());
        assertFalse(reloadedSettings.mobHeadbangEnabled());
        assertFalse(reloadedSettings.eq().activeOwnProfile().builtIn());
    }
}
