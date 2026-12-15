package dev.fugu.companion.fabric.client.jukebox;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.fabric.jukebox.ClientAudioCache;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionClient;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionStore;
import dev.fugu.companion.fabric.jukebox.ProgressiveRangeAudioSource;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated client coordinator for FuguJukebox inside FuguCompanion (JB-14).
 * Manages lifecycle, 6 keybindings, networking, sync-aware audio engine, cover cache, HUD, and 3D world cover renderer.
 */
public final class JukeboxClientMod {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-jukebox");
    private static final double VOLUME_KEY_STEP = 0.05;
    public static final KeyMapping.Category JUKEBOX_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("fugu-companion", "jukebox"));

    public static final int DEFAULT_OPEN_UI_KEY = GLFW.GLFW_KEY_COMMA;
    public static final int DEFAULT_PLAY_PAUSE_KEY = GLFW.GLFW_KEY_PERIOD;
    public static final int DEFAULT_NEXT_KEY = GLFW.GLFW_KEY_RIGHT_BRACKET;
    public static final int DEFAULT_PREV_KEY = GLFW.GLFW_KEY_LEFT_BRACKET;
    public static final int DEFAULT_VOL_UP_KEY = GLFW.GLFW_KEY_EQUAL;
    public static final int DEFAULT_VOL_DOWN_KEY = GLFW.GLFW_KEY_MINUS;

    private static volatile boolean initialized;
    private static JukeboxClientState state;
    private static ClientAudioCache diskCache;
    private static ProgressiveRangeAudioSource rangeSource;
    private static JukeboxAudioEngine audioEngine;
    private static CoverTextureCache coverCache;
    private static RemoteCoverCache remoteCoverCache;
    private static JukeboxSubscriptionStore subscriptionStore;
    private static JukeboxSubscriptionClient subscriptionClient;

    private static KeyMapping openUiKey;
    private static KeyMapping playPauseKey;
    private static KeyMapping nextKey;
    private static KeyMapping prevKey;
    private static KeyMapping volUpKey;
    private static KeyMapping volDownKey;

    private static int helloRetryTicks;
    private static int helloRetriesRemaining;

    private JukeboxClientMod() {}

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        Minecraft client = Minecraft.getInstance();
        Path gameDir = (client != null && client.gameDirectory != null) ? client.gameDirectory.toPath() : Path.of(".");
        diskCache = ClientAudioCache.forGameDir(gameDir);
        diskCache.cleanupStaleTempFiles();
        rangeSource = new ProgressiveRangeAudioSource(diskCache);
        state = new JukeboxClientState();
        audioEngine = new JukeboxAudioEngine(state, rangeSource);
        coverCache = new CoverTextureCache(state, diskCache, rangeSource);
        remoteCoverCache = new RemoteCoverCache();
        subscriptionStore = JukeboxSubscriptionStore.forGameDir(gameDir);
        subscriptionClient = new JukeboxSubscriptionClient(subscriptionStore);

        state.setCoverCachedChecker(diskCache::hasCover);
        state.setCoverTokenRequester(JukeboxNetworking::sendRequestCoverToken);
        state.setEventListener(new StateListener());

        JukeboxVolumeSync.bind(state.volumeController(), audioEngine::refreshAllVolumes);
        JukeboxNetworking.register();
        JukeboxInteractionHandler.register();
        coverCache.registerReloadListener();
        remoteCoverCache.registerReloadListener();
        JukeboxNowPlayingHud.register();
        JukeboxWorldCoverRenderer.register();
        registerKeyMappings();
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            if (subscriptionClient != null) {
                subscriptionClient.close();
            }
            if (remoteCoverCache != null) {
                remoteCoverCache.close();
            }
        });

        LOG.info("Fugu Jukebox client module initialized (cache={})", diskCache.rootDir());
    }

    private static void registerKeyMappings() {
        openUiKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jukebox_open_ui",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_OPEN_UI_KEY,
                                JUKEBOX_CATEGORY));
        playPauseKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jukebox_play_pause",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_PLAY_PAUSE_KEY,
                                JUKEBOX_CATEGORY));
        nextKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jukebox_next",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_NEXT_KEY,
                                JUKEBOX_CATEGORY));
        prevKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jukebox_prev",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_PREV_KEY,
                                JUKEBOX_CATEGORY));
        volUpKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jukebox_vol_up",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_VOL_UP_KEY,
                                JUKEBOX_CATEGORY));
        volDownKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jukebox_vol_down",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_VOL_DOWN_KEY,
                                JUKEBOX_CATEGORY));
    }

    public static void onPlayJoin(Minecraft client) {
        if (!initialized) {
            return;
        }
        audioEngine.stopAll();
        coverCache.clear(client);
        if (remoteCoverCache != null) {
            remoteCoverCache.clear(client);
        }
        state.onDisconnect();
        helloRetriesRemaining = 10;
        helloRetryTicks = 0;
        JukeboxNetworking.sendHello();
    }

    public static void onDisconnect(Minecraft client) {
        if (!initialized) {
            return;
        }
        helloRetriesRemaining = 0;
        audioEngine.stopAll();
        coverCache.clear(client);
        if (remoteCoverCache != null) {
            remoteCoverCache.clear(client);
        }
        if (subscriptionClient != null) {
            subscriptionClient.cancelAllActiveAuth();
        }
        state.onDisconnect();
        if (client != null && client.gui != null && client.gui.screen() instanceof JukeboxSettingsScreen) {
            client.gui.setScreen(null);
        }
    }

    public static void onLevelChange(Minecraft client) {
        if (!initialized) {
            return;
        }
        audioEngine.stopAll();
        coverCache.clear(client);
        state.onLevelChange();
    }

    public static void onClientTick(Minecraft client) {
        if (!initialized || client == null) {
            return;
        }
        if (helloRetriesRemaining > 0 && !state.isHelloReceived() && client.getConnection() != null) {
            if (helloRetryTicks <= 0) {
                JukeboxNetworking.sendHello();
                helloRetriesRemaining--;
                helloRetryTicks = 10;
            } else {
                helloRetryTicks--;
            }
        }

        JukeboxVolumeSync.tickFlush();
        coverCache.tick(client);
        if (remoteCoverCache != null) {
            remoteCoverCache.tick(client);
        }
        updateListenerAndBackpackPositions(client);
        handleKeyMappings(client);
    }

    public static void onS2cBytes(Minecraft client, byte[] bytes) {
        if (!initialized || bytes == null || bytes.length == 0) {
            return;
        }
        try {
            state.handleS2cBytes(bytes, System.currentTimeMillis());
        } catch (Exception ex) {
            LOG.debug("jukebox s2c decode failed err={}", ex.getClass().getSimpleName());
        }
    }

    /**
     * Invoked by SoundEngineMixin on HEAD of SoundEngine#play(SoundInstance) for SoundSource.RECORDS.
     * Returns true ONLY when an authoritative server VANILLA_DISC interrupt matches and local EQ playback starts.
     */
    public static boolean tryInterceptVanillaDisc(SoundInstance soundInstance, SoundManager soundManager) {
        if (!initialized || soundInstance == null || soundManager == null) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.level == null) {
            return false;
        }
        Identifier id = soundInstance.getIdentifier();
        if (id == null) {
            return false;
        }
        String worldKey = client.level.dimension().identifier().toString();
        Optional<JukeboxClientState.VanillaDiscInterrupt> match =
                state.matchVanillaDiscInterrupt(
                        worldKey,
                        soundInstance.getX(),
                        soundInstance.getY(),
                        soundInstance.getZ(),
                        id.toString());
        if (match.isEmpty()) {
            return false;
        }
        soundInstance.resolve(soundManager);
        Sound sound = soundInstance.getSound();
        if (sound == null
                || sound == SoundManager.EMPTY_SOUND
                || sound == SoundManager.INTENTIONALLY_EMPTY_SOUND) {
            return false;
        }
        return audioEngine.startVanillaDiscInterrupt(match.get(), sound.getPath());
    }

    public static JukeboxClientState state() {
        if (!initialized) {
            init();
        }
        return state;
    }

    public static JukeboxAudioEngine audioEngine() {
        if (!initialized) {
            init();
        }
        return audioEngine;
    }

    public static CoverTextureCache coverCache() {
        if (!initialized) {
            init();
        }
        return coverCache;
    }

    public static RemoteCoverCache remoteCoverCache() {
        if (!initialized) {
            init();
        }
        return remoteCoverCache;
    }

    public static JukeboxSubscriptionStore subscriptionStore() {
        if (!initialized) {
            init();
        }
        return subscriptionStore;
    }

    public static JukeboxSubscriptionClient subscriptionClient() {
        if (!initialized) {
            init();
        }
        return subscriptionClient;
    }

    private static void updateListenerAndBackpackPositions(Minecraft client) {
        if (client.player == null || client.level == null) {
            return;
        }
        String worldKey = client.level.dimension().identifier().toString();
        double masterVol =
                client.options == null ? 1.0 : client.options.getSoundSourceVolume(SoundSource.MASTER);
        double recordsVol =
                client.options == null ? 1.0 : client.options.getSoundSourceVolume(SoundSource.RECORDS);
        var eye = client.player.getEyePosition();
        audioEngine.updateListenerPose(
                new JukeboxAudioEngine.ListenerPose(
                        worldKey,
                        eye.x,
                        eye.y,
                        eye.z,
                        client.player.getYRot(),
                        masterVol,
                        recordsVol,
                        client.player.getUUID().toString()));

        // Track live entity positions for BACKPACK jukeboxes and clear/prune non-BACKPACK entries
        Set<String> activeBackpackIds = new HashSet<>();
        for (JukeboxClientState.ClientJukeboxSession session : state.sessions()) {
            if (session.mode() != JukeboxClientState.SessionMode.BACKPACK) {
                audioEngine.clearLivePosition(session.sessionId());
                continue;
            }
            activeBackpackIds.add(session.sessionId());
            if (session.ownerUuid().isBlank()) {
                continue;
            }
            try {
                UUID ownerId = UUID.fromString(session.ownerUuid());
                for (AbstractClientPlayer p : client.level.players()) {
                    if (ownerId.equals(p.getUUID())) {
                        audioEngine.updateLivePosition(
                                session.sessionId(), worldKey, p.getX(), p.getY(), p.getZ());
                        break;
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        audioEngine.retainLivePositions(activeBackpackIds);
    }

    private static void handleKeyMappings(Minecraft client) {
        if (client.player == null || client.getConnection() == null) {
            return;
        }
        while (openUiKey != null && openUiKey.consumeClick()) {
            client.getConnection().sendCommand("jb ui");
        }
        while (playPauseKey != null && playPauseKey.consumeClick()) {
            JukeboxNetworking.sendKeyAction("PLAY_PAUSE");
        }
        while (nextKey != null && nextKey.consumeClick()) {
            JukeboxNetworking.sendKeyAction("NEXT");
        }
        while (prevKey != null && prevKey.consumeClick()) {
            JukeboxNetworking.sendKeyAction("PREV");
        }
        while (volUpKey != null && volUpKey.consumeClick()) {
            if (state.isHelloReceived()) {
                JukeboxVolumeSync.adjustOwnVolume(VOLUME_KEY_STEP);
            } else {
                JukeboxNetworking.sendKeyAction("VOL_UP");
            }
            showVolumeFeedback(client);
        }
        while (volDownKey != null && volDownKey.consumeClick()) {
            if (state.isHelloReceived()) {
                JukeboxVolumeSync.adjustOwnVolume(-VOLUME_KEY_STEP);
            } else {
                JukeboxNetworking.sendKeyAction("VOL_DOWN");
            }
            showVolumeFeedback(client);
        }
    }

    private static void showVolumeFeedback(Minecraft client) {
        if (client.player != null) {
            int pct = (int) Math.round(JukeboxVolumeSync.ownVolume() * 100.0);
            client.player.sendOverlayMessage(
                    Component.literal("♪ 自分のジュークボックス音量: " + pct + "%"));
        }
    }

    private static final class StateListener implements JukeboxClientState.StateEventListener {
        @Override
        public void onHelloAck(
                long epoch, String mediaBaseUrl, String gatewayMode, PlayerJukeboxSettings settings) {
            helloRetriesRemaining = 0;
            audioEngine.refreshAllEq();
            audioEngine.refreshAllVolumes();
            LOG.info("Jukebox HELLO_ACK epoch={} mode={}", epoch, gatewayMode);
        }

        @Override
        public void onSettingsSync(PlayerJukeboxSettings settings) {
            audioEngine.refreshAllEq();
            audioEngine.refreshAllVolumes();
        }

        @Override
        public void onSessionUpsert(JukeboxClientState.ClientJukeboxSession session) {
            audioEngine.onSessionUpsert(session);
            if (session.track() != null && !session.track().coverHash().isBlank()) {
                coverCache.onCoverTokenAvailable(session.track().coverHash());
            }
        }

        @Override
        public void onSessionStop(String sessionId, String instanceId, long interruptEpoch) {
            audioEngine.stopSession(sessionId);
        }

        @Override
        public void onSyncState(JukeboxProtocol.SyncState syncState) {
            audioEngine.refreshAllEq();
            audioEngine.refreshAllVolumes();
        }

        @Override
        public void onSyncClock(JukeboxProtocol.SyncClock syncClock, long nowClientMs) {
            audioEngine.onSyncClock(syncClock, nowClientMs);
        }

        @Override
        public void onCoverToken(JukeboxClientState.CoverTokenEntry entry) {
            coverCache.onCoverTokenAvailable(entry.hash());
        }

        @Override
        public void onOpenUi(JukeboxClientState.OpenUiRequest request) {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.gui == null) {
                return;
            }
            client.mouseHandler.releaseMouse();
            client.gui.setScreen(
                    new JukeboxSettingsScreen(request.instanceId(), request.isOwner(), request.tab()));
        }

        @Override
        public void onToast(JukeboxClientState.ToastMessage toast) {
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.player != null && toast != null && !toast.message().isBlank()) {
                client.player.sendOverlayMessage(Component.literal(toast.message()));
            }
        }

        @Override
        public void onReset(boolean disconnect) {
            audioEngine.stopAll();
        }
    }
}
