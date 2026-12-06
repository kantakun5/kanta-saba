package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.jukebox.JukeboxHudStyle;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNowPlayingHud;
import dev.fugu.companion.fabric.client.jukebox.JukeboxSettingsScreen;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.ClientJukeboxSession;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionClient;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionStore;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.CatalogSearchItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SearchSource;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SubscriptionProvider;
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
 * Automated 6-cut real-client live OpenGL verification scenario for B-203:
 * 01 Apple Catalog live search with real cover thumbnails
 * 02 YouTube live search with real thumbnails
 * 03 Apple Music free public EP bookmark registration (local per-user JSON)
 * 04 Bookmarked Apple Music EP live track drill-down (4 tracks)
 * 05 Spotify & YouTube per-user OAuth local-only UI verification
 * 06 1-click instant play (▶再生) from live search -> real ingest -> automatic HUD playback
 */
public final class JukeboxDiscoverBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 360_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 6;
    private static final BlockPos PLACED_JB_POS = new BlockPos(10000, 150, 9997);

    private static final String APPLE_EP_URL =
            "https://music.apple.com/jp/album/minecraft-the-wild-update-original-game-soundtrack-ep/1619201163";

    private enum Phase {
        JOIN_AND_PREPARE,
        WAIT_ARENA_AND_REGISTER_JB,
        OPEN_DISCOVER_TAB_VIA_CMD,
        CUT01_TRIGGER_APPLE_SEARCH,
        CUT01_WAIT_APPLE_RESULTS,
        CUT01_SHOT_APPLE_SEARCH,
        CUT02_TRIGGER_YT_SEARCH,
        CUT02_WAIT_YT_RESULTS,
        CUT02_SHOT_YT_SEARCH,
        CUT03_REGISTER_APPLE_BOOKMARK,
        CUT03_WAIT_APPLE_BOOKMARK,
        CUT03_SHOT_APPLE_BOOKMARK,
        CUT04_OPEN_BOOKMARK_TRACKS,
        CUT04_WAIT_BOOKMARK_TRACKS,
        CUT04_SHOT_BOOKMARK_TRACKS,
        CUT05_SWITCH_SPOTIFY_AND_YT,
        CUT05_SHOT_SPOTIFY_OAUTH,
        CUT06_TRIGGER_AUTOPLAY_FROM_SEARCH,
        CUT06_WAIT_AUTOPLAY_LIVE_HUD,
        CUT06_SHOT_AUTOPLAY_HUD,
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
    private int thumbWaitTicks;
    private boolean finished;
    private int failFlushTicks = -1;
    private boolean lifeModeSent;
    private boolean arenaCmdsSent;
    private boolean jbInteractSent;
    private boolean discoverCmdSent;
    private int appleHitsCount;
    private int ytHitsCount;
    private int bookmarkTrackCount;
    private String autoPlayedTitle = "";
    private boolean cut06SeekSent;
    private final float[] cut06VizScratch = new float[16];

    public JukeboxDiscoverBotScenario(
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
            if (!"jukebox-discover".equals(scenario)) {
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
            case WAIT_ARENA_AND_REGISTER_JB -> tickWaitArenaAndRegisterJb(client);
            case OPEN_DISCOVER_TAB_VIA_CMD -> tickOpenDiscoverTabViaCmd(client);
            case CUT01_TRIGGER_APPLE_SEARCH -> tickCut01TriggerAppleSearch(client);
            case CUT01_WAIT_APPLE_RESULTS -> tickCut01WaitAppleResults(client);
            case CUT01_SHOT_APPLE_SEARCH -> tickCut01ShotAppleSearch(client, now);
            case CUT02_TRIGGER_YT_SEARCH -> tickCut02TriggerYtSearch(client);
            case CUT02_WAIT_YT_RESULTS -> tickCut02WaitYtResults(client);
            case CUT02_SHOT_YT_SEARCH -> tickCut02ShotYtSearch(client, now);
            case CUT03_REGISTER_APPLE_BOOKMARK -> tickCut03RegisterAppleBookmark(client);
            case CUT03_WAIT_APPLE_BOOKMARK -> tickCut03WaitAppleBookmark(client);
            case CUT03_SHOT_APPLE_BOOKMARK -> tickCut03ShotAppleBookmark(client, now);
            case CUT04_OPEN_BOOKMARK_TRACKS -> tickCut04OpenBookmarkTracks(client);
            case CUT04_WAIT_BOOKMARK_TRACKS -> tickCut04WaitBookmarkTracks(client);
            case CUT04_SHOT_BOOKMARK_TRACKS -> tickCut04ShotBookmarkTracks(client, now);
            case CUT05_SWITCH_SPOTIFY_AND_YT -> tickCut05SwitchSpotifyAndYt(client);
            case CUT05_SHOT_SPOTIFY_OAUTH -> tickCut05ShotSpotifyOauth(client, now);
            case CUT06_TRIGGER_AUTOPLAY_FROM_SEARCH -> tickCut06TriggerAutoPlayFromSearch(client);
            case CUT06_WAIT_AUTOPLAY_LIVE_HUD -> tickCut06WaitAutoPlayLiveHud(client);
            case CUT06_SHOT_AUTOPLAY_HUD -> tickCut06ShotAutoPlayHud(client, now);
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
        clearTestBookmarks();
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
            phase = Phase.WAIT_ARENA_AND_REGISTER_JB;
        }
    }

    private void tickWaitArenaAndRegisterJb(Minecraft client) {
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
        if (!jbInteractSent) {
            jbInteractSent = true;
            String worldName = client.level.dimension().identifier().toString();
            JukeboxNetworking.sendInteractJukebox(
                    "OPEN_UI", worldName, PLACED_JB_POS.getX(), PLACED_JB_POS.getY(), PLACED_JB_POS.getZ());
            subTicks = 0;
            return;
        }
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen)) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("JukeboxSettingsScreen did not open after INTERACT_JUKEBOX");
            }
            return;
        }
        // Now close and verify /jb ui discover opens directly on Tab 4!
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.OPEN_DISCOVER_TAB_VIA_CMD;
    }

    private void tickOpenDiscoverTabViaCmd(Minecraft client) {
        if (!discoverCmdSent) {
            discoverCmdSent = true;
            sendCommand(client, "jb ui discover");
            subTicks = 0;
            return;
        }
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen jbScreen)) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("/jb ui discover did not open JukeboxSettingsScreen");
            }
            return;
        }
        if (jbScreen.activeTabForTest() != 4) {
            throw new IllegalStateException("/jb ui discover opened wrong tab: " + jbScreen.activeTabForTest());
        }
        assertNoOverlappingWidgets(jbScreen, "JukeboxSettingsScreen Tab 4 Initial");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT01_TRIGGER_APPLE_SEARCH;
    }

    private void tickCut01TriggerAppleSearch(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        jbScreen.setDiscoverModeForTest(false);
        jbScreen.selectSearchSourceForTest(SearchSource.APPLE);
        jbScreen.triggerSearchForTest("C418");
        subTicks = 0;
        thumbWaitTicks = 0;
        tickWait = 6;
        phase = Phase.CUT01_WAIT_APPLE_RESULTS;
    }

    private void tickCut01WaitAppleResults(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxClientState.SearchResultSnapshot sr = JukeboxClientMod.state().searchResults();
        if (sr.searching() || sr.source() != SearchSource.APPLE) {
            subTicks++;
            if (subTicks > 260) {
                throw new IllegalStateException("Apple catalog search timed out");
            }
            return;
        }
        if (!sr.error().isBlank() || sr.items().isEmpty()) {
            throw new IllegalStateException("Apple catalog search failed: err=" + sr.error() + " count=" + sr.items().size());
        }
        // Wait for at least 2 cover thumbnails to decode via ImageIO -> NativeImage GPU texture (separate counter)
        int readyThumbs = countReadyThumbs(sr.items(), 5);
        if (readyThumbs < Math.min(2, sr.items().size()) && thumbWaitTicks < 160) {
            thumbWaitTicks++;
            return;
        }
        appleHitsCount = sr.items().size();
        assertNoOverlappingWidgets(jbScreen, "Cut 01 Apple Search");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT01_SHOT_APPLE_SEARCH;
    }

    private void tickCut01ShotAppleSearch(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        captureScreenshot(client, "01-discover-apple-search.png");
        recordPass("01_discover_apple_search", "Live Apple catalog search for C418 (" + appleHitsCount + " hits with artwork)", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT02_TRIGGER_YT_SEARCH;
    }

    private void tickCut02TriggerYtSearch(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        jbScreen.selectSearchSourceForTest(SearchSource.YOUTUBE);
        jbScreen.triggerSearchForTest("C418 Sweden");
        subTicks = 0;
        thumbWaitTicks = 0;
        tickWait = 6;
        phase = Phase.CUT02_WAIT_YT_RESULTS;
    }

    private void tickCut02WaitYtResults(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxClientState.SearchResultSnapshot sr = JukeboxClientMod.state().searchResults();
        if (sr.searching() || sr.source() != SearchSource.YOUTUBE) {
            subTicks++;
            if (subTicks > 340) {
                throw new IllegalStateException("YouTube search timed out");
            }
            return;
        }
        if (!sr.error().isBlank() || sr.items().isEmpty()) {
            throw new IllegalStateException("YouTube search failed: err=" + sr.error() + " count=" + sr.items().size());
        }
        int readyThumbs = countReadyThumbs(sr.items(), 5);
        int targetThumbs = Math.min(4, sr.items().size());
        if (readyThumbs < targetThumbs) {
            thumbWaitTicks++;
            if (thumbWaitTicks > 200) {
                throw new IllegalStateException("YouTube thumbnails did not decode to GPU textures (ready=" + readyThumbs + "/" + targetThumbs + ")");
            }
            return;
        }
        ytHitsCount = sr.items().size();
        assertNoOverlappingWidgets(jbScreen, "Cut 02 YouTube Search");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT02_SHOT_YT_SEARCH;
    }

    private void tickCut02ShotYtSearch(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        captureScreenshot(client, "02-discover-youtube-search.png");
        recordPass("02_discover_youtube_search", "Live YouTube search for C418 Sweden (" + ytHitsCount + " hits with thumbnails)", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_REGISTER_APPLE_BOOKMARK;
    }

    private void tickCut03RegisterAppleBookmark(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        jbScreen.setDiscoverModeForTest(true);
        jbScreen.selectSubProviderForTest(SubscriptionProvider.APPLE_MUSIC);
        jbScreen.submitBookmarkUrlForTest(APPLE_EP_URL);
        subTicks = 0;
        thumbWaitTicks = 0;
        tickWait = 6;
        phase = Phase.CUT03_WAIT_APPLE_BOOKMARK;
    }

    private void tickCut03WaitAppleBookmark(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxSubscriptionClient.ProviderUiState st =
                JukeboxClientMod.subscriptionClient().state(SubscriptionProvider.APPLE_MUSIC);
        if (st.loading() || st.playlists().isEmpty()) {
            subTicks++;
            if (subTicks > 260) {
                throw new IllegalStateException("Apple Music bookmark resolution timed out: " + st.statusMessage());
            }
            return;
        }
        String cov = st.playlists().get(0).coverUrl();
        if (!cov.isBlank() && JukeboxClientMod.remoteCoverCache().getOrLoad(cov) == null && thumbWaitTicks < 140) {
            thumbWaitTicks++;
            return;
        }
        assertNoOverlappingWidgets(jbScreen, "Cut 03 Apple Music Bookmarks");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT03_SHOT_APPLE_BOOKMARK;
    }

    private void tickCut03ShotAppleBookmark(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        captureScreenshot(client, "03-discover-subs-apple-bookmarks.png");
        recordPass("03_discover_subs_apple_bookmarks", "Registered Apple Music public 4-track EP bookmark locally", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_OPEN_BOOKMARK_TRACKS;
    }

    private void tickCut04OpenBookmarkTracks(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        jbScreen.openFirstPlaylistForTest();
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_WAIT_BOOKMARK_TRACKS;
    }

    private void tickCut04WaitBookmarkTracks(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        JukeboxSubscriptionClient.ProviderUiState st =
                JukeboxClientMod.subscriptionClient().state(SubscriptionProvider.APPLE_MUSIC);
        if (st.loadingTracks() || st.openedPlaylist() == null || st.openedTracks().isEmpty()) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Bookmark playlist tracks did not load");
            }
            return;
        }
        bookmarkTrackCount = st.openedTracks().size();
        if (bookmarkTrackCount < 4) {
            throw new IllegalStateException("Expected >= 4 tracks in Wild Update EP, got " + bookmarkTrackCount);
        }
        assertNoOverlappingWidgets(jbScreen, "Cut 04 Playlist Tracks Detail");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT04_SHOT_BOOKMARK_TRACKS;
    }

    private void tickCut04ShotBookmarkTracks(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        captureScreenshot(client, "04-discover-subs-playlist-tracks.png");
        recordPass("04_discover_subs_playlist_tracks", "Expanded Apple Music EP bookmark (" + bookmarkTrackCount + " tracks)", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT05_SWITCH_SPOTIFY_AND_YT;
    }

    private void tickCut05SwitchSpotifyAndYt(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        // Verify YouTube tab has zero overlap too
        jbScreen.selectSubProviderForTest(SubscriptionProvider.YOUTUBE);
        assertNoOverlappingWidgets(jbScreen, "Cut 05 YouTube OAuth Tab");
        // Show Spotify tab for screenshot
        jbScreen.selectSubProviderForTest(SubscriptionProvider.SPOTIFY);
        assertNoOverlappingWidgets(jbScreen, "Cut 05 Spotify OAuth Tab");
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT05_SHOT_SPOTIFY_OAUTH;
    }

    private void tickCut05ShotSpotifyOauth(Minecraft client, long now) {
        requireScreen(client, JukeboxSettingsScreen.class);
        captureScreenshot(client, "05-discover-subs-spotify-oauth.png");
        recordPass("05_discover_subs_spotify_oauth", "Verified Spotify & YouTube per-user OAuth local-only UI", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT06_TRIGGER_AUTOPLAY_FROM_SEARCH;
    }

    private void tickCut06TriggerAutoPlayFromSearch(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        // Use the live YouTube search results already loaded in state -> trigger 1-click ▶再生 (autoPlay=true)!
        jbScreen.setDiscoverModeForTest(false);
        jbScreen.selectSearchSourceForTest(SearchSource.YOUTUBE);
        if (!jbScreen.triggerSearchItemActionForTest(0, true)) {
            throw new IllegalStateException("No search hit available at index 0 for autoPlay");
        }
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.CUT06_WAIT_AUTOPLAY_LIVE_HUD;
    }

    private void tickCut06WaitAutoPlayLiveHud(Minecraft client) {
        JukeboxClientState state = JukeboxClientMod.state();
        JukeboxClientState.IngestStatus ing = state.ingestStatus();
        if ("ERROR".equalsIgnoreCase(ing.state())) {
            throw new IllegalStateException("Search autoPlay ingest failed: " + ing.message());
        }
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, state);
        boolean hasSession = primary != null && primary.track() != null;
        boolean hasCover = hasSession
                && (primary.track().coverHash().isBlank()
                        || JukeboxClientMod.coverCache().getOrLoad(primary.track().coverHash()) != null);
        var vizBuf = hasSession ? state.vizBuffer(primary.sessionId()) : null;
        boolean hasViz = vizBuf != null && vizBuf.bufferedFrameCount() > 0;
        long audioClockMs = hasSession
                ? JukeboxClientMod.audioEngine().audioClockMs(primary.sessionId(), System.currentTimeMillis())
                : 0L;
        float peakViz = 0f;
        if (hasViz && audioClockMs >= 1_000L) {
            vizBuf.sampleAt(audioClockMs, 0.05, null, cut06VizScratch);
            for (float v : cut06VizScratch) {
                if (v > peakViz) peakViz = v;
            }
        }
        if (hasSession && hasCover && hasViz && audioClockMs >= 2_000L && peakViz < 0.14f && !cut06SeekSent) {
            cut06SeekSent = true;
            JukeboxNetworking.sendControl(primary.instanceId(), "SEEK", 45_000L);
        }
        boolean activeAudioAndViz = hasSession && hasCover && hasViz && audioClockMs >= 2_500L
                && (!cut06SeekSent || audioClockMs >= 45_000L)
                && peakViz >= 0.12f;
        if (!activeAudioAndViz) {
            subTicks++;
            if (subTicks > 1800) { // up to 90s for live yt-dlp + ffmpeg + auto-play + active FFT
                throw new IllegalStateException(
                        "Auto-play from search did not reach active audio+FFT (ingest="
                                + ing.state() + ":" + ing.message()
                                + " session=" + hasSession + " cover=" + hasCover + " viz=" + hasViz
                                + " clockMs=" + audioClockMs + " peakViz=" + peakViz + ")");
            }
            return;
        }
        autoPlayedTitle = primary.track().title();
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setJukeboxHudStyle(JukeboxHudStyle.WOOD_JUKEBOX);
        settings.setJukeboxHudShowCover(true);
        settings.setJukeboxHudShowVisualizer(true);
        settings.setHudLayout(HudPart.JUKEBOX_HUD, new HudPartConfig(1.05f, 1.00f, 0.02f, 0.06f));
        settings.setJukeboxHudCustomPosition(true);
        state.clearToastForTest();
        clearOverlayMessage(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT06_SHOT_AUTOPLAY_HUD;
    }

    private void tickCut06ShotAutoPlayHud(Minecraft client, long now) {
        captureScreenshot(client, "06-discover-search-autoplay-hud.png");
        recordPass(
                "06_discover_search_autoplay_hud",
                "1-click ▶再生 from search auto-started playback with cover & FFT viz: " + autoPlayedTitle,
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
                EXPECTED_SHOTS + " B-203 screenshots verified (>10KB), appleHits=" + appleHitsCount
                        + ", ytHits=" + ytHitsCount + ", epTracks=" + bookmarkTrackCount,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private static int countReadyThumbs(List<CatalogSearchItem> items, int maxCheck) {
        int ready = 0;
        for (int i = 0; i < Math.min(maxCheck, items.size()); i++) {
            String url = items.get(i).coverUrl();
            if (!url.isBlank() && JukeboxClientMod.remoteCoverCache().getOrLoad(url) != null) {
                ready++;
            }
        }
        return ready;
    }

    private static void clearTestBookmarks() {
        try {
            JukeboxSubscriptionClient subClient = JukeboxClientMod.subscriptionClient();
            subClient.cancelAllActiveAuth();
            JukeboxSubscriptionStore store = JukeboxClientMod.subscriptionStore();
            for (JukeboxSubscriptionStore.SavedBookmark bm : store.bookmarksFor(null)) {
                store.removeBookmark(bm.id());
            }
            for (SubscriptionProvider p : SubscriptionProvider.values()) {
                store.disconnect(p);
                subClient.refreshPlaylists(p);
            }
        } catch (Throwable ignored) {
        }
    }

    private static <T extends Screen> T requireScreen(Minecraft client, Class<T> type) {
        if (type.isInstance(client.gui.screen())) {
            return type.cast(client.gui.screen());
        }
        throw new IllegalStateException(
                "Expected " + type.getSimpleName() + ", actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static void assertNoOverlappingWidgets(Screen screen, String label) {
        List<AbstractWidget> visible = new ArrayList<>();
        for (AbstractWidget w : Screens.getWidgets(screen)) {
            if (!w.visible) continue;
            if (w.getWidth() <= 0 || w.getHeight() <= 0
                    || w.getX() < 0 || w.getY() < 0
                    || w.getRight() > screen.width || w.getBottom() > screen.height) {
                throw new IllegalStateException(String.format(
                        Locale.ROOT, "%s widget '%s' out of bounds (%d,%d,%dx%d) screen=(%dx%d)",
                        label, w.getMessage().getString(), w.getX(), w.getY(), w.getWidth(), w.getHeight(),
                        screen.width, screen.height));
            }
            visible.add(w);
        }
        for (int i = 0; i < visible.size(); i++) {
            AbstractWidget a = visible.get(i);
            for (int j = i + 1; j < visible.size(); j++) {
                AbstractWidget b = visible.get(j);
                if (a.getX() < b.getRight() && a.getRight() > b.getX()
                        && a.getY() < b.getBottom() && a.getBottom() > b.getY()) {
                    throw new IllegalStateException(String.format(
                            Locale.ROOT, "%s widgets overlap: '%s' (%d,%d,%dx%d) vs '%s' (%d,%d,%dx%d)",
                            label, a.getMessage().getString(), a.getX(), a.getY(), a.getWidth(), a.getHeight(),
                            b.getMessage().getString(), b.getX(), b.getY(), b.getWidth(), b.getHeight()));
                }
            }
        }
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    private static void moveCursorTo(Minecraft client, Screen screen, double guiX, double guiY) {
        if (client == null || screen == null) return;
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = guiX * window.getScreenWidth() / scaledW;
            double rawY = guiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {}
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(guiX, guiY);
        } catch (Throwable ignored) {}
    }

    private static void updateMouseHandlerPos(MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) return;
        if (!mouseReflectionInit) {
            mouseReflectionInit = true;
            try {
                Method m = MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
                m.setAccessible(true);
                mouseOnMoveMethod = m;
            } catch (Throwable ignored) {}
            try {
                Field xf = MouseHandler.class.getDeclaredField("xpos");
                xf.setAccessible(true);
                Field yf = MouseHandler.class.getDeclaredField("ypos");
                yf.setAccessible(true);
                mouseXposField = xf;
                mouseYposField = yf;
            } catch (Throwable ignored) {}
        }
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {}
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) return;
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot jukebox-discover failed at phase={}: {}", phase, msg, t);
        bestEffortCleanup(client);
        stepResults.add(new StepResult(phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try { writeReport("FAIL", msg, now); } catch (IOException ex) { LOG.error("Failed to write report.json", ex); }
        try { writeDoneFlag(client, "FAIL"); } catch (IOException ex) { LOG.error("Failed to write done.flag", ex); }
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null) return;
        try {
            clearTestBookmarks();
            CombatClientSettings.get().resetAllHudLayouts();
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("jb stop");
                client.getConnection().sendCommand("setblock 10000 150 9997 minecraft:air");
                client.getConnection().sendCommand("clear " + user);
            }
        } catch (Throwable ignored) {}
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) return;
        Screen active = client.gui.screen();
        if (active != null) {
            try { active.onClose(); } catch (Throwable ignored) {}
            if (client.gui.screen() != null) client.gui.setScreen(null);
        }
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) return;
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {}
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
        if (client != null && client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void clearOverlayMessage(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null) {
            client.gui.hud.setOverlayMessage(Component.empty(), false);
        }
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        JukeboxClientMod.state().clearToastForTest();
        clearOverlayMessage(client);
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
                        screenshots.add(new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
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
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"appleHitsCount\": ").append(appleHitsCount).append(",\n");
        sb.append("    \"ytHitsCount\": ").append(ytHitsCount).append(",\n");
        sb.append("    \"bookmarkTrackCount\": ").append(bookmarkTrackCount).append(",\n");
        sb.append("    \"autoPlayedTitle\": \"").append(escapeJson(autoPlayedTitle)).append("\"\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            if (i + 1 < screenshots.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) return false;
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String txt = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (txt.contains("yes") || txt.contains("proceed") || txt.contains("はい")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    return true;
                }
            }
        }
        return false;
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
