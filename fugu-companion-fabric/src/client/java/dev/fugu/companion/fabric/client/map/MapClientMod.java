package dev.fugu.companion.fabric.client.map;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client lifecycle, keybindings and tile prefetch for Fugu Map (B-242c).
 *
 * <p>Keys (all rebindable in Controls, category {@code fugu-companion:map}): {@code M} toggles the
 * full-map screen, {@code B} creates a personal quick pin at the player position with no modal UI,
 * {@code N} toggles minimap visibility with a toast. Missing terrain tiles around the player are
 * requested from the server on chunk changes, throttled well below the server's per-second cap.
 */
public final class MapClientMod {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final KeyMapping.Category MAP_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("fugu-companion", "map"));

    public static final int DEFAULT_OPEN_MAP_KEY = GLFW.GLFW_KEY_M;
    public static final int DEFAULT_QUICK_PIN_KEY = GLFW.GLFW_KEY_B;
    public static final int DEFAULT_TOGGLE_MINIMAP_KEY = GLFW.GLFW_KEY_N;

    private static final long TILE_SCAN_INTERVAL_MS = 2_000L;
    private static final long TILE_CHUNK_RETRY_MS = 3_000L;
    private static final int TILE_REQUESTS_PER_SECOND_BUDGET = 8;

    private static volatile boolean initialized;
    private static KeyMapping openMapKey;
    private static KeyMapping quickPinKey;
    private static KeyMapping toggleMinimapKey;

    private static boolean hasLastChunk;
    private static int lastChunkX;
    private static int lastChunkZ;
    private static long lastTileScanMs;
    private static long tileWindowStartMs;
    private static int tileRequestsInWindow;
    private static final Map<Long, Long> lastTileRequestByChunk = new HashMap<>();

    private MapClientMod() {}

    public static void init() {
        synchronized (MapClientMod.class) {
            if (initialized) {
                return;
            }
            initialized = true;
        }
        Minecraft client = Minecraft.getInstance();
        Path gameDir = (client != null && client.gameDirectory != null) ? client.gameDirectory.toPath() : Path.of(".");
        MapClientSettings.get().ensureLoaded(gameDir);

        MapNetworking.register();
        MinimapHudOverlay.register();
        MapNavHudOverlay.register();

        openMapKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.map_open",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_OPEN_MAP_KEY,
                                MAP_CATEGORY));
        quickPinKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.map_quick_pin",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_QUICK_PIN_KEY,
                                MAP_CATEGORY));
        toggleMinimapKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.map_toggle_minimap",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_TOGGLE_MINIMAP_KEY,
                                MAP_CATEGORY));

        ClientTickEvents.END_CLIENT_TICK.register(MapClientMod::onClientTick);
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, disconnectClient) -> disconnectClient.execute(MapClientMod::onDisconnect));
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register(
                (levelClient, level) -> resetMapClientState());

        LOG.info("Fugu Map client module initialized (keys: M=map, B=quick pin, N=minimap toggle)");
    }

    /** Opens the full-map screen, returning to {@code returnScreen} when it is closed. */
    public static void openMapScreen(Minecraft mc, Screen returnScreen) {
        if (mc == null || mc.gui == null) {
            return;
        }
        mc.mouseHandler.releaseMouse();
        mc.gui.setScreen(new FuguMapScreen(returnScreen));
    }

    public static void onClientTick(Minecraft mc) {
        if (!initialized || mc == null) {
            return;
        }
        if (mc.gameDirectory != null) {
            MapClientSettings.get().ensureLoaded(mc.gameDirectory.toPath());
        }
        handleKeys(mc);
        tickTileRequests(mc);
        tickMapNavArrival(mc);
    }

    /**
     * B-296: navigation arrival (cancel send + once-only latch + inactive reset) runs on the
     * client tick, not during rendering, so screen/F1/cut-in suppression cannot delay or
     * duplicate it, and blocked arrivals never toast on return.
     */
    private static void tickMapNavArrival(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            MapNavHudOverlay.resetArrivalTracking();
            return;
        }
        MapClientState state = MapClientState.get();
        MapClientState.NavGuidance guidance = MapNetworking.computeGuidance(mc, state);
        MapNavHudOverlay.advanceArrival(mc, state, guidance);
    }

    private static void handleKeys(Minecraft mc) {
        while (openMapKey != null && openMapKey.consumeClick()) {
            if (mc.gui == null) {
                continue;
            }
            if (mc.gui.screen() instanceof FuguMapScreen) {
                mc.gui.setScreen(null);
            } else if (mc.gui.screen() == null && mc.player != null) {
                openMapScreen(mc, null);
            }
        }
        while (quickPinKey != null && quickPinKey.consumeClick()) {
            // No modal: pin the current position immediately (no-op without a player).
            MapNetworking.sendQuickPin(mc);
        }
        while (toggleMinimapKey != null && toggleMinimapKey.consumeClick()) {
            boolean visible = MapClientSettings.get().toggleMinimapVisible();
            MapClientState.get().pushToast(visible ? "ミニマップ: ON" : "ミニマップ: OFF");
        }
    }

    /**
     * Requests tiles for uncached chunks inside the current zoom radius when the player changes
     * chunk (plus a slow rescan for still-missing chunks). Sends are budgeted to
     * {@value #TILE_REQUESTS_PER_SECOND_BUDGET}/second, below the server's 10/second cap, and any
     * given chunk is retried at most every {@value #TILE_CHUNK_RETRY_MS}ms.
     */
    private static void tickTileRequests(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            hasLastChunk = false;
            return;
        }
        int chunkX = ((int) Math.floor(mc.player.getX())) >> 4;
        int chunkZ = ((int) Math.floor(mc.player.getZ())) >> 4;
        long now = System.currentTimeMillis();
        boolean chunkChanged = !hasLastChunk || chunkX != lastChunkX || chunkZ != lastChunkZ;
        if (!chunkChanged && now - lastTileScanMs < TILE_SCAN_INTERVAL_MS) {
            return;
        }
        hasLastChunk = true;
        lastChunkX = chunkX;
        lastChunkZ = chunkZ;
        lastTileScanMs = now;

        if (now - tileWindowStartMs >= 1_000L) {
            tileWindowStartMs = now;
            tileRequestsInWindow = 0;
        }
        if (tileRequestsInWindow >= TILE_REQUESTS_PER_SECOND_BUDGET) {
            return;
        }
        int radius = MapClientSettings.get().zoomLevel().chunksRadius();
        var tileCache = MapClientState.get().tileCache();
        List<long[]> missing = new ArrayList<>();
        for (int cz = chunkZ - radius; cz <= chunkZ + radius; cz++) {
            for (int cx = chunkX - radius; cx <= chunkX + radius; cx++) {
                if (tileCache.contains(cx, cz)) {
                    continue;
                }
                long key = ((long) cx << 32) ^ (cz & 0xFFFF_FFFFL);
                Long lastRequest = lastTileRequestByChunk.get(key);
                if (lastRequest != null && now - lastRequest < TILE_CHUNK_RETRY_MS) {
                    continue;
                }
                long distSq = (long) (cx - chunkX) * (cx - chunkX) + (long) (cz - chunkZ) * (cz - chunkZ);
                missing.add(new long[] {cx, cz, distSq, key});
            }
        }
        if (missing.isEmpty()) {
            return;
        }
        missing.sort(Comparator.comparingLong(entry -> entry[2]));
        String worldName = MapNetworking.serverWorldName(mc);
        for (long[] entry : missing) {
            if (tileRequestsInWindow >= TILE_REQUESTS_PER_SECOND_BUDGET) {
                break;
            }
            boolean sent =
                    MapNetworking.sendRequestTiles(
                            mc.player.getUUID(), worldName, (int) entry[0], (int) entry[1]);
            if (sent) {
                tileRequestsInWindow++;
                lastTileRequestByChunk.put(entry[3], now);
            } else {
                // Channel unavailable: stop trying until the next scan.
                break;
            }
        }
        if (lastTileRequestByChunk.size() > 4096) {
            lastTileRequestByChunk.clear();
        }
    }

    public static void onDisconnect() {
        resetMapClientState();
    }

    public static void onLevelChange() {
        resetMapClientState();
    }

    private static void resetMapClientState() {
        MapClientState.get().reset();
        MapNavHudOverlay.resetArrivalTracking();
        MapTileAtlas.get().release();
        hasLastChunk = false;
        lastTileScanMs = 0L;
        tileWindowStartMs = 0L;
        tileRequestsInWindow = 0;
        lastTileRequestByChunk.clear();
    }
}
