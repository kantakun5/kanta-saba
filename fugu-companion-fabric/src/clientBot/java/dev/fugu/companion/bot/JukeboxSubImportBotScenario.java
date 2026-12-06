package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.jukebox.JukeboxHudStyle;
import dev.fugu.companion.client.jukebox.JukeboxUiLabels;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNowPlayingHud;
import dev.fugu.companion.fabric.client.jukebox.JukeboxSettingsScreen;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.ClientJukeboxSession;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.TrackMeta;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated 5-cut real-client live verification scenario for B-195 Part B:
 * public Spotify & Apple Music URL/EP auto-import -> library -> auto-album -> live playback HUD.
 */
public final class JukeboxSubImportBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 360_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 5;
    private static final BlockPos PLACED_JB_POS = new BlockPos(10000, 150, 9997);

    // Permanent public Minecraft soundtrack URLs (Spotify track, Apple Music song, Apple Music 4-track EP)
    private static final String SPOTIFY_TRACK_URL =
            "https://open.spotify.com/track/1OJxI8lIWRqBvouJxW1nzN";
    private static final String APPLE_SONG_URL =
            "https://music.apple.com/jp/album/sweden/1867885113?i=1867885632";
    private static final String APPLE_EP_URL =
            "https://music.apple.com/jp/album/minecraft-the-wild-update-original-game-soundtrack-ep/1619201163";

    private enum Phase {
        JOIN_AND_PREPARE,
        WAIT_ARENA_AND_OPEN_JB,
        WAIT_JB_OPEN_AND_PASTE_SPOTIFY,
        CUT08_SHOT_SPOTIFY_URL,
        CUT09_WAIT_LIVE_PROGRESS,
        CUT09_SHOT_LIVE_PROGRESS,
        WAIT_SPOTIFY_DONE,
        WAIT_APPLE_SONG_DONE,
        WAIT_APPLE_EP_DONE,
        CUT10_WAIT_COVERS,
        CUT10_SHOT_LIBRARY,
        CUT11_SWITCH_ALBUM_TAB,
        CUT11_SHOT_ALBUM,
        CUT12_START_PLAYBACK,
        CUT12_WAIT_PLAYING,
        CUT12_SHOT_HUD,
        CLEANUP,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_AND_PREPARE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int failFlushTicks = -1;
    private boolean lifeModeSent;
    private boolean arenaCmdsSent;
    private String spotifyJobId = "";
    private String appleSongJobId = "";
    private String appleEpJobId = "";
    private String spotifyTrackId = "";
    private int importedTracksCount;
    private int importedAlbumsCount;

    public JukeboxSubImportBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
        if (failFlushTicks >= 0) {
            if (failFlushTicks == 0) {
                failFlushTicks = -1;
                shutdownClient(client);
            } else {
                failFlushTicks--;
            }
            return;
        }
        if (finished) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"jukebox-sub-import".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case WAIT_ARENA_AND_OPEN_JB -> tickWaitArenaAndOpenJb(client);
            case WAIT_JB_OPEN_AND_PASTE_SPOTIFY -> tickWaitJbOpenAndPasteSpotify(client);
            case CUT08_SHOT_SPOTIFY_URL -> tickCut08ShotSpotifyUrl(client, now);
            case CUT09_WAIT_LIVE_PROGRESS -> tickCut09WaitLiveProgress(client);
            case CUT09_SHOT_LIVE_PROGRESS -> tickCut09ShotLiveProgress(client, now);
            case WAIT_SPOTIFY_DONE -> tickWaitSpotifyDone(client, now);
            case WAIT_APPLE_SONG_DONE -> tickWaitAppleSongDone(client, now);
            case WAIT_APPLE_EP_DONE -> tickWaitAppleEpDone(client, now);
            case CUT10_WAIT_COVERS -> tickCut10WaitCovers(client);
            case CUT10_SHOT_LIBRARY -> tickCut10ShotLibrary(client, now);
            case CUT11_SWITCH_ALBUM_TAB -> tickCut11SwitchAlbumTab(client);
            case CUT11_SHOT_ALBUM -> tickCut11ShotAlbum(client, now);
            case CUT12_START_PLAYBACK -> tickCut12StartPlayback(client);
            case CUT12_WAIT_PLAYING -> tickCut12WaitPlaying(client);
            case CUT12_SHOT_HUD -> tickCut12ShotHud(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null
                || !JukeboxClientMod.state().isHelloReceived()) {
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 40) {
            subTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to switch to LIFE mode");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.options.keyPlayerList.setDown(false);

        if (!arenaCmdsSent) {
            arenaCmdsSent = true;
            sendCommand(client, "gamemode survival " + user);
            sendCommand(client, "clear " + user);
            sendCommand(client, "forceload add 9990 9990 10010 10010");
            sendCommand(client, "fill 9996 149 9994 10002 149 10002 minecraft:stone");
            sendCommand(client, "fill 9996 150 9994 10002 155 10002 minecraft:air");
            sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            sendCommand(client, "tp " + user + " 10000.5 150 10001.7 facing 10000.5 150.85 9997.5");
            subTicks = 0;
            tickWait = 12;
            phase = Phase.WAIT_ARENA_AND_OPEN_JB;
        }
    }

    private void tickWaitArenaAndOpenJb(Minecraft client) {
        if (client.level == null || !client.level.getBlockState(PLACED_JB_POS).is(Blocks.JUKEBOX)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Jukebox block did not appear at " + PLACED_JB_POS);
            }
            return;
        }
        String worldKey = client.level.dimension().identifier().toString();
        JukeboxNetworking.sendInteractJukebox(
                "OPEN_UI", worldKey, PLACED_JB_POS.getX(), PLACED_JB_POS.getY(), PLACED_JB_POS.getZ());
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_JB_OPEN_AND_PASTE_SPOTIFY;
    }

    private void tickWaitJbOpenAndPasteSpotify(Minecraft client) {
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen jbScreen)) {
            subTicks++;
            if (subTicks == 25 && client.level != null) {
                String worldKey = client.level.dimension().identifier().toString();
                JukeboxNetworking.sendInteractJukebox(
                        "OPEN_UI", worldKey, PLACED_JB_POS.getX(), PLACED_JB_POS.getY(), PLACED_JB_POS.getZ());
            }
            if (subTicks > 80) {
                throw new IllegalStateException("JukeboxSettingsScreen did not open");
            }
            return;
        }
        jbScreen.selectTabForTest(0);
        EditBox urlBox = findUrlBox(jbScreen);
        urlBox.setValue(SPOTIFY_TRACK_URL);
        urlBox.setCursorPosition(0);
        jbScreen.setFocused(urlBox);
        assertNoOverlappingWidgets(jbScreen, "JukeboxSettingsScreen Tab 1 (Spotify URL)");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT08_SHOT_SPOTIFY_URL;
    }

    private void tickCut08ShotSpotifyUrl(Minecraft client, long now) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "08-sub-import-spotify-url-box.png");
        recordPass("08_sub_import_spotify_url_box", "Spotify public track URL entered in Jukebox Tab 1 URL box", now);

        Button addSingleBtn = assertButtonVisibleAndInBounds(jbScreen, JukeboxUiLabels.BTN_ADD_SINGLE);
        pressButton(addSingleBtn);
        LOG.info("Submitted live Spotify track ingest via UI button: {}", SPOTIFY_TRACK_URL);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT09_WAIT_LIVE_PROGRESS;
    }

    private void tickCut09WaitLiveProgress(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxClientState.IngestStatus st = JukeboxClientMod.state().ingestStatus();
        String state = st != null ? st.state().toUpperCase(Locale.ROOT) : "";
        if ("ERROR".equals(state)) {
            throw new IllegalStateException("Spotify live ingest failed early: " + st.message());
        }
        boolean activeProgress =
                "DOWNLOADING".equals(state)
                        || "ANALYZING".equals(state)
                        || "COVER_SEARCH".equals(state)
                        || "DONE".equals(state);
        if (!activeProgress) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Spotify ingest did not enter active progress state (last=" + state + ")");
            }
            return;
        }
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT09_SHOT_LIVE_PROGRESS;
    }

    private void tickCut09ShotLiveProgress(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxClientState.IngestStatus st = JukeboxClientMod.state().ingestStatus();
        String detail = st == null ? "" : (st.state() + " / " + st.message() + " / " + st.trackTitle());
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "09-sub-import-live-progress.png");
        recordPass("09_sub_import_live_progress", "Live Spotify ingest progress strip: " + detail, now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_SPOTIFY_DONE;
    }

    private void tickWaitSpotifyDone(Minecraft client, long now) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxClientState.IngestStatus st = JukeboxClientMod.state().ingestStatus();
        String state = st != null ? st.state().toUpperCase(Locale.ROOT) : "";
        if ("ERROR".equals(state)) {
            throw new IllegalStateException("Spotify track live ingest failed: " + st.message());
        }
        List<TrackMeta> tracks = JukeboxClientMod.state().library().tracks();
        if (!"DONE".equals(state) || tracks.isEmpty()) {
            subTicks++;
            if ("DONE".equals(state) && subTicks % 20 == 0) {
                JukeboxNetworking.sendRequestLibrary(0);
            }
            if (subTicks > 2400) {
                throw new IllegalStateException(
                        "Timed out waiting for Spotify track ingest (state=" + state + " tracks=" + tracks.size() + ")");
            }
            return;
        }
        spotifyJobId = st.jobId();
        TrackMeta matched = tracks.stream()
                .filter(t -> t.title().toLowerCase(Locale.ROOT).contains("subwoofer"))
                .findFirst()
                .orElse(tracks.get(0));
        spotifyTrackId = matched.trackId();
        recordPass(
                "live_spotify_track_imported",
                "Imported Spotify track: " + matched.title() + " - " + matched.artist() + " (id=" + spotifyTrackId + ")",
                now);

        // Submit Apple Music single song via UI URL box
        EditBox urlBox = findUrlBox(jbScreen);
        urlBox.setValue(APPLE_SONG_URL);
        urlBox.setCursorPosition(0);
        Button addSingleBtn = assertButtonVisibleAndInBounds(jbScreen, JukeboxUiLabels.BTN_ADD_SINGLE);
        pressButton(addSingleBtn);
        LOG.info("Submitted live Apple Music single song ingest via UI button: {}", APPLE_SONG_URL);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.WAIT_APPLE_SONG_DONE;
    }

    private void tickWaitAppleSongDone(Minecraft client, long now) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxClientState.IngestStatus st = JukeboxClientMod.state().ingestStatus();
        boolean isNewJob = st != null && !st.jobId().isBlank() && !st.jobId().equals(spotifyJobId);
        String state = isNewJob ? st.state().toUpperCase(Locale.ROOT) : "";
        if ("ERROR".equals(state)) {
            throw new IllegalStateException("Apple Music song live ingest failed: " + st.message());
        }
        List<TrackMeta> tracks = JukeboxClientMod.state().library().tracks();
        if (!isNewJob || !"DONE".equals(state) || tracks.size() < 2) {
            subTicks++;
            if (isNewJob && "DONE".equals(state) && subTicks % 20 == 0) {
                JukeboxNetworking.sendRequestLibrary(0);
            }
            if (subTicks > 2400) {
                throw new IllegalStateException(
                        "Timed out waiting for Apple Music song ingest (state=" + state + " tracks=" + tracks.size() + ")");
            }
            return;
        }
        appleSongJobId = st.jobId();
        TrackMeta sweden = tracks.stream()
                .filter(t -> t.title().toLowerCase(Locale.ROOT).contains("sweden"))
                .findFirst()
                .orElse(tracks.get(tracks.size() - 1));
        recordPass(
                "live_apple_song_imported",
                "Imported Apple Music song: " + sweden.title() + " - " + sweden.artist() + " (tracks=" + tracks.size() + ")",
                now);

        // Submit Apple Music 4-track EP via UI URL box + Playlist button
        EditBox urlBox = findUrlBox(jbScreen);
        urlBox.setValue(APPLE_EP_URL);
        urlBox.setCursorPosition(0);
        Button addPlaylistBtn = assertButtonVisibleAndInBounds(jbScreen, JukeboxUiLabels.BTN_ADD_PLAYLIST);
        pressButton(addPlaylistBtn);
        LOG.info("Submitted live Apple Music 4-track EP ingest via UI button: {}", APPLE_EP_URL);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.WAIT_APPLE_EP_DONE;
    }

    private void tickWaitAppleEpDone(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxClientState.IngestStatus st = JukeboxClientMod.state().ingestStatus();
        boolean isNewJob =
                st != null
                        && !st.jobId().isBlank()
                        && !st.jobId().equals(spotifyJobId)
                        && !st.jobId().equals(appleSongJobId);
        String state = isNewJob ? st.state().toUpperCase(Locale.ROOT) : "";
        if ("ERROR".equals(state)) {
            throw new IllegalStateException("Apple Music EP live ingest failed: " + st.message());
        }
        JukeboxClientState.LibrarySnapshot lib = JukeboxClientMod.state().library();
        if (!isNewJob || !"DONE".equals(state) || lib.albums().isEmpty() || lib.tracks().size() < 4) {
            subTicks++;
            if (isNewJob && "DONE".equals(state) && subTicks % 20 == 0) {
                JukeboxNetworking.sendRequestLibrary(0);
            }
            if (subTicks > 4800) {
                throw new IllegalStateException(
                        "Timed out waiting for Apple Music EP ingest (state="
                                + state
                                + " tracks="
                                + lib.tracks().size()
                                + " albums="
                                + lib.albums().size()
                                + ")");
            }
            return;
        }
        appleEpJobId = st.jobId();
        importedTracksCount = lib.tracks().size();
        importedAlbumsCount = lib.albums().size();
        Album epAlbum = lib.albums().get(0);
        recordPass(
                "live_apple_ep_imported",
                "Auto-imported Apple Music EP album='"
                        + epAlbum.name()
                        + "' ("
                        + epAlbum.trackIds().size()
                        + " tracks; total tracks="
                        + importedTracksCount
                        + ")",
                now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT10_WAIT_COVERS;
    }

    private void tickCut10WaitCovers(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        List<TrackMeta> tracks = JukeboxClientMod.state().library().tracks();
        boolean allCoversReady = true;
        int checkCount = Math.min(6, tracks.size());
        for (int i = 0; i < checkCount; i++) {
            String hash = tracks.get(i).coverHash();
            if (hash != null && !hash.isBlank()) {
                if (JukeboxClientMod.coverCache().getOrLoad(hash) == null) {
                    allCoversReady = false;
                }
            }
        }
        if (!allCoversReady && subTicks < 100) {
            subTicks++;
            return;
        }
        assertNoOverlappingWidgets(jbScreen, "JukeboxSettingsScreen Tab 1 (Imported Library)");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT10_SHOT_LIBRARY;
    }

    private void tickCut10ShotLibrary(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "10-sub-import-library-spotify-apple.png");
        recordPass(
                "10_sub_import_library_spotify_apple",
                "Tab 1 library showing " + importedTracksCount + " live-imported Spotify & Apple Music tracks",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT11_SWITCH_ALBUM_TAB;
    }

    private void tickCut11SwitchAlbumTab(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        jbScreen.selectTabForTest(1);
        assertNoOverlappingWidgets(jbScreen, "JukeboxSettingsScreen Tab 2 (Auto Album)");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT11_SHOT_ALBUM;
    }

    private void tickCut11ShotAlbum(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "11-sub-import-auto-album-tab.png");
        recordPass(
                "11_sub_import_auto_album_tab",
                "Tab 2 showing auto-created Apple Music EP album (" + importedAlbumsCount + " album)",
                now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT12_START_PLAYBACK;
    }

    private void tickCut12StartPlayback(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "jb play " + spotifyTrackId);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT12_WAIT_PLAYING;
    }

    private void tickCut12WaitPlaying(Minecraft client) {
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, JukeboxClientMod.state());
        boolean hasSession = primary != null && primary.track() != null;
        boolean hasCover = hasSession
                && (primary.track().coverHash().isBlank()
                        || JukeboxClientMod.coverCache().getOrLoad(primary.track().coverHash()) != null);
        boolean hasViz = hasSession && JukeboxClientMod.state().vizBuffer(primary.sessionId()) != null;
        if (!hasSession || !hasCover || !hasViz) {
            subTicks++;
            if (subTicks == 30 || subTicks == 60) {
                sendCommand(client, "jb play " + spotifyTrackId);
            }
            if (subTicks > 140) {
                throw new IllegalStateException(
                        "Imported Spotify track playback/cover/viz did not become ready (track="
                                + spotifyTrackId
                                + " session="
                                + hasSession
                                + " cover="
                                + hasCover
                                + " viz="
                                + hasViz
                                + ")");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setJukeboxHudStyle(JukeboxHudStyle.WOOD_JUKEBOX);
        settings.setJukeboxHudShowCover(true);
        settings.setJukeboxHudShowVisualizer(true);
        settings.setHudLayout(HudPart.JUKEBOX_HUD, new HudPartConfig(1.12f, 1.00f, 0.04f, 0.45f));
        settings.setJukeboxHudCustomPosition(true);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.CUT12_SHOT_HUD;
    }

    private void tickCut12ShotHud(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "12-sub-import-now-playing-hud.png");
        recordPass(
                "12_sub_import_now_playing_hud",
                "Live playback of Spotify-imported track with real cover art & 16-bar FFT waveform in WOOD_JUKEBOX HUD",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        bestEffortCleanup(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SHOTS + " screenshots, got " + screenshots.size());
        }
        for (ScreenshotRecord shot : screenshots) {
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() <= MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass(
                "cleanup_and_verify",
                EXPECTED_SHOTS + " Part B screenshots verified (>10KB), tracks=" + importedTracksCount + ", albums=" + importedAlbumsCount,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private static EditBox findUrlBox(Screen screen) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof EditBox eb && "URL".equals(eb.getMessage().getString())) {
                return eb;
            }
        }
        throw new IllegalStateException("JukeboxSettingsScreen missing URL EditBox");
    }

    private static void pressButton(Button button) {
        double cx = button.getX() + button.getWidth() * 0.5;
        double cy = button.getY() + button.getHeight() * 0.5;
        button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
    }

    private static <T extends Screen> T requireScreen(Minecraft client, Class<T> type) {
        if (type.isInstance(client.gui.screen())) {
            return type.cast(client.gui.screen());
        }
        throw new IllegalStateException(
                "Expected "
                        + type.getSimpleName()
                        + ", actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static void assertNoOverlappingWidgets(Screen screen, String label) {
        List<AbstractWidget> visible = new ArrayList<>();
        for (AbstractWidget w : Screens.getWidgets(screen)) {
            if (!w.visible) {
                continue;
            }
            if (w.getWidth() <= 0
                    || w.getHeight() <= 0
                    || w.getX() < 0
                    || w.getY() < 0
                    || w.getRight() > screen.width
                    || w.getBottom() > screen.height) {
                throw new IllegalStateException(
                        String.format(
                                Locale.ROOT,
                                "%s widget '%s' out of bounds (%d,%d,%dx%d) screen=(%dx%d)",
                                label,
                                w.getMessage().getString(),
                                w.getX(),
                                w.getY(),
                                w.getWidth(),
                                w.getHeight(),
                                screen.width,
                                screen.height));
            }
            visible.add(w);
        }
        for (int i = 0; i < visible.size(); i++) {
            AbstractWidget a = visible.get(i);
            for (int j = i + 1; j < visible.size(); j++) {
                AbstractWidget b = visible.get(j);
                if (a.getX() < b.getRight()
                        && a.getRight() > b.getX()
                        && a.getY() < b.getBottom()
                        && a.getBottom() > b.getY()) {
                    throw new IllegalStateException(
                            String.format(
                                    Locale.ROOT,
                                    "%s widgets overlap: '%s' (%d,%d,%dx%d) vs '%s' (%d,%d,%dx%d)",
                                    label,
                                    a.getMessage().getString(),
                                    a.getX(),
                                    a.getY(),
                                    a.getWidth(),
                                    a.getHeight(),
                                    b.getMessage().getString(),
                                    b.getX(),
                                    b.getY(),
                                    b.getWidth(),
                                    b.getHeight()));
                }
            }
        }
    }

    private static Button assertButtonVisibleAndInBounds(Screen screen, String needle) {
        Button found = null;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button && button.getMessage().getString().contains(needle)) {
                found = button;
                break;
            }
        }
        if (found == null) {
            throw new IllegalStateException(screen.getClass().getSimpleName() + " missing " + needle + " button");
        }
        if (!found.visible || !found.active) {
            throw new IllegalStateException(needle + " button not visible/active");
        }
        if (found.getX() < 0 || found.getY() < 0 || found.getRight() > screen.width || found.getBottom() > screen.height) {
            throw new IllegalStateException(needle + " button out of bounds");
        }
        return found;
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    private static void moveCursorTo(Minecraft client, Screen screen, double guiX, double guiY) {
        if (client == null || screen == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = guiX * window.getScreenWidth() / scaledW;
            double rawY = guiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(guiX, guiY);
        } catch (Throwable ignored) {
        }
    }

    private static void updateMouseHandlerPos(
            MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        if (!mouseReflectionInit) {
            mouseReflectionInit = true;
            try {
                Method m = MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
                m.setAccessible(true);
                mouseOnMoveMethod = m;
            } catch (Throwable ignored) {
                mouseOnMoveMethod = null;
            }
            try {
                Field xf = MouseHandler.class.getDeclaredField("xpos");
                xf.setAccessible(true);
                Field yf = MouseHandler.class.getDeclaredField("ypos");
                yf.setAccessible(true);
                mouseXposField = xf;
                mouseYposField = yf;
            } catch (Throwable ignored) {
                mouseXposField = null;
                mouseYposField = null;
            }
        }
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {
            }
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot jukebox-sub-import failed at phase={}: {}", phase, msg, t);
        bestEffortCleanup(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
                        Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        try {
            writeDoneFlag(client, "FAIL");
        } catch (IOException ex) {
            LOG.error("Failed to write done.flag", ex);
        }
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            CombatClientSettings.get().resetAllHudLayouts();
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("jb stop");
                client.getConnection().sendCommand("setblock 10000 150 9997 minecraft:air");
                client.getConnection().sendCommand("clear " + user);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        clearClientChat(client);
        clearVanillaToasts(client);
        Path dir = resolveOutDir(client);
        Path outPath = dir.resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(
                                new ScreenshotRecord(
                                        fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) {
            return Path.of(outDirRaw);
        }
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void writeDoneFlag(Minecraft client, String status) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("done.flag"),
                "status=" + status + "\nfinishedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"importedTracksCount\": ").append(importedTracksCount).append(",\n");
        sb.append("    \"importedAlbumsCount\": ").append(importedAlbumsCount).append(",\n");
        sb.append("    \"spotifyTrackId\": \"").append(escapeJson(spotifyTrackId)).append("\"\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(step.name()))
                    .append("\", \"status\": \"")
                    .append(escapeJson(step.status()))
                    .append("\", \"detail\": \"")
                    .append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ")
                    .append(step.durationMs())
                    .append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(shot.name()))
                    .append("\", \"path\": \"")
                    .append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ")
                    .append(shot.bytes())
                    .append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ")
                        || label.contains("拒否")
                        || label.contains("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    pressButton(button);
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) {
            client.gui.setScreen(null);
        }
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
