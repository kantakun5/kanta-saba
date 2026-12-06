package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNowPlayingHud;
import dev.fugu.companion.fabric.client.jukebox.JukeboxSettingsScreen;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.ClientJukeboxSession;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.SessionMode;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.ListeningEntry;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated 14-cut real-client multiplayer verification scenario for B-165 FuguJukebox v2.
 */
public final class JukeboxV2BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 14;

    private static final String HOST_BOT = "fugubot2";
    private static final String TRACK1_ID = "trk_v2shot01";
    private static final BlockPos PLACED_JB_POS = new BlockPos(10000, 150, 9997);
    private static final BlockPos PLACED_BASE_POS = new BlockPos(10000, 149, 9997);

    private enum Phase {
        JOIN_AND_WAIT_HOST,
        PREPARE_ARENA,
        REGISTER_PLACED_JB,
        CUT01_PLAY_WAIT,
        CUT01_SHOT,
        CUT02_BACKPACK_TRIGGER,
        CUT02_BACKPACK_WAIT,
        CUT02_SHOT,
        CUT03_REPLACE_JB,
        CUT03_WAIT_PLACED,
        CUT03_FILL_HOTBAR,
        CUT03_TOAST_WAIT,
        CUT03_SHOT,
        CUT04_SETUP_PIG,
        CUT04_WAIT_HEADBANG,
        CUT04_SHOT,
        CUT05_SYNC_NEAR_WAIT,
        CUT05_SHOT,
        CUT06_SYNC_FAR_WAIT,
        CUT06_SHOT,
        CUT07_OPEN_UI_WAIT,
        CUT07_SHOT,
        CUT08_ALBUM_WAIT,
        CUT08_SHOT,
        CUT09_EQ_SELECT_WAIT,
        CUT09_SHOT,
        CUT10_SYNC_TAB_WAIT,
        CUT10_SHOT,
        CUT11_SOUND_OPTIONS_WAIT,
        CUT11_SHOT,
        CUT12_TAB_OVERLAY_WAIT,
        CUT12_SHOT,
        CUT13_UNLISTEN_AND_PLAY,
        CUT13_INSERT_DISC,
        CUT13_DISC_WAIT,
        CUT13_SHOT,
        CUT14_FALLBACK_WAIT,
        CUT14_SHOT,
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

    private Phase phase = Phase.JOIN_AND_WAIT_HOST;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int cut03HotbarFillTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private boolean arenaCmdsSent;
    private boolean hostDetected;
    private long prevToastAtMs;
    private long cut03ShotAtMs;
    private boolean sync3dObserved;
    private boolean sync2dObserved;
    private int tabRosterCountObserved;
    private boolean vanillaDiscObserved;
    private boolean fallbackGuiObserved;

    public JukeboxV2BotScenario(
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
            if (!"jukebox-v2".equals(scenario)) {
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
            case JOIN_AND_WAIT_HOST -> tickJoinAndWaitHost(client);
            case PREPARE_ARENA -> tickPrepareArena(client);
            case REGISTER_PLACED_JB -> tickRegisterPlacedJb(client);
            case CUT01_PLAY_WAIT -> tickCut01PlayWait(client);
            case CUT01_SHOT -> tickCut01Shot(client, now);
            case CUT02_BACKPACK_TRIGGER -> tickCut02BackpackTrigger(client);
            case CUT02_BACKPACK_WAIT -> tickCut02BackpackWait(client);
            case CUT02_SHOT -> tickCut02Shot(client, now);
            case CUT03_REPLACE_JB -> tickCut03ReplaceJb(client);
            case CUT03_WAIT_PLACED -> tickCut03WaitPlaced(client);
            case CUT03_FILL_HOTBAR -> tickCut03FillHotbar(client);
            case CUT03_TOAST_WAIT -> tickCut03ToastWait(client);
            case CUT03_SHOT -> tickCut03Shot(client, now);
            case CUT04_SETUP_PIG -> tickCut04SetupPig(client);
            case CUT04_WAIT_HEADBANG -> tickCut04WaitHeadbang(client);
            case CUT04_SHOT -> tickCut04Shot(client, now);
            case CUT05_SYNC_NEAR_WAIT -> tickCut05SyncNearWait(client);
            case CUT05_SHOT -> tickCut05Shot(client, now);
            case CUT06_SYNC_FAR_WAIT -> tickCut06SyncFarWait(client);
            case CUT06_SHOT -> tickCut06Shot(client, now);
            case CUT07_OPEN_UI_WAIT -> tickCut07OpenUiWait(client);
            case CUT07_SHOT -> tickCut07Shot(client, now);
            case CUT08_ALBUM_WAIT -> tickCut08AlbumWait(client);
            case CUT08_SHOT -> tickCut08Shot(client, now);
            case CUT09_EQ_SELECT_WAIT -> tickCut09EqSelectWait(client);
            case CUT09_SHOT -> tickCut09Shot(client, now);
            case CUT10_SYNC_TAB_WAIT -> tickCut10SyncTabWait(client);
            case CUT10_SHOT -> tickCut10Shot(client, now);
            case CUT11_SOUND_OPTIONS_WAIT -> tickCut11SoundOptionsWait(client);
            case CUT11_SHOT -> tickCut11Shot(client, now);
            case CUT12_TAB_OVERLAY_WAIT -> tickCut12TabOverlayWait(client);
            case CUT12_SHOT -> tickCut12Shot(client, now);
            case CUT13_UNLISTEN_AND_PLAY -> tickCut13UnlistenAndPlay(client);
            case CUT13_INSERT_DISC -> tickCut13InsertDisc(client);
            case CUT13_DISC_WAIT -> tickCut13DiscWait(client);
            case CUT13_SHOT -> tickCut13Shot(client, now);
            case CUT14_FALLBACK_WAIT -> tickCut14FallbackWait(client);
            case CUT14_SHOT -> tickCut14Shot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndWaitHost(Minecraft client) {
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
                throw new IllegalStateException("Failed to ensure LIFE mode on join");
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

        Path hostReadyFlag = resolveOutDir(client).resolve("host-ready.flag");
        if (!Files.isRegularFile(hostReadyFlag) || findSessionByOwner(HOST_BOT) == null) {
            subTicks++;
            if (subTicks > 1000) {
                throw new IllegalStateException(
                        "Timed out waiting for host " + HOST_BOT + " ready flag/session");
            }
            return;
        }
        hostDetected = true;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PREPARE_ARENA;
    }

    private void tickPrepareArena(Minecraft client) {
        if (!arenaCmdsSent) {
            arenaCmdsSent = true;
            sendCommand(client, "gamemode survival " + user);
            sendCommand(client, "clear " + user);
            sendCommand(client, "effect clear " + user);
            sendCommand(client, "effect give " + user + " minecraft:resistance 600 4 true");
            sendCommand(client, "effect give " + user + " minecraft:regeneration 600 2 true");
            sendCommand(client, "forceload add 9990 9990 10010 10010");
            sendCommand(client, "forceload add 10070 9998 10080 10010");
            sendCommand(client, "fill 9996 149 9994 10002 149 10002 minecraft:stone");
            sendCommand(client, "fill 9996 150 9994 10002 155 10002 minecraft:air");
            sendCommand(client, "fill 10072 149 10001 10078 149 10007 minecraft:stone");
            sendCommand(client, "fill 10072 150 10001 10078 155 10007 minecraft:air");
            sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            sendCommand(client, "tp " + user + " 10000.5 150 10001.7 facing 10000.5 150.85 9997.5");
            sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
            subTicks = 0;
            tickWait = 12;
            return;
        }
        if (client.level == null || !client.level.getBlockState(PLACED_JB_POS).is(Blocks.JUKEBOX)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Placed jukebox block did not appear at " + PLACED_JB_POS);
            }
            return;
        }
        String worldKey = client.level.dimension().identifier().toString();
        JukeboxNetworking.sendInteractJukebox(
                "OPEN_UI", worldKey, PLACED_JB_POS.getX(), PLACED_JB_POS.getY(), PLACED_JB_POS.getZ());
        subTicks = 0;
        tickWait = 10;
        phase = Phase.REGISTER_PLACED_JB;
    }

    private void tickRegisterPlacedJb(Minecraft client) {
        closeCurrentScreen(client);
        if (JukeboxClientMod.state().library().tracks().isEmpty()) {
            JukeboxNetworking.sendRequestLibrary(0);
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Seeded tracks did not load in library");
            }
            tickWait = 4;
            return;
        }
        sendCommand(client, "jb play " + TRACK1_ID);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT01_PLAY_WAIT;
    }

    private void tickCut01PlayWait(Minecraft client) {
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, JukeboxClientMod.state());
        boolean ready =
                primary != null
                        && JukeboxClientMod.audioEngine().isOwn(primary)
                        && primary.mode() == SessionMode.PLACED
                        && primary.track() != null
                        && TRACK1_ID.equals(primary.track().trackId())
                        && JukeboxClientMod.coverCache().getOrLoad(primary.track().coverHash()) != null
                        && JukeboxClientMod.state().vizBuffer(primary.sessionId()) != null;
        if (!ready) {
            subTicks++;
            if (subTicks == 30 || subTicks == 60) {
                sendCommand(client, "jb play " + TRACK1_ID);
            }
            if (subTicks > 120) {
                throw new IllegalStateException("Cut 01 placed playback/cover/viz did not become ready");
            }
            return;
        }
        aimAt(client.player, new Vec3(10000.5, 150.85, 9997.5));
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 20;
        phase = Phase.CUT01_SHOT;
    }

    private void tickCut01Shot(Minecraft client, long now) {
        aimAt(client.player, new Vec3(10000.5, 150.85, 9997.5));
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-world-placed-and-hud.png");
        recordPass("01_world_placed_and_hud", "placed jukebox + 3D cover + HUD + 16-bar viz", now);
        clearInventoryIfNonEmpty(client, user);
        sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
        sendCommand(client, "tp " + user + " 10000.5 150 9999.5 facing 10000.5 148.8 9997.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT02_BACKPACK_TRIGGER;
    }

    private void tickCut02BackpackTrigger(Minecraft client) {
        if (subTicks == 0) {
            aimAt(client.player, new Vec3(10000.5, 150.5, 9997.5));
            subTicks = 1;
            tickWait = 3;
            return;
        }
        sendCommand(client, "jb backpack");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_BACKPACK_WAIT;
    }

    private void tickCut02BackpackWait(Minecraft client) {
        ClientJukeboxSession own = findOwnSession(JukeboxClientMod.state());
        LocalPlayer player = client.player;
        boolean hasBackDisplay = false;
        if (client.level != null && player != null) {
            AABB box = new AABB(
                    player.getX() - 2.5,
                    player.getY() - 1.0,
                    player.getZ() - 2.5,
                    player.getX() + 2.5,
                    player.getY() + 3.0,
                    player.getZ() + 2.5);
            hasBackDisplay = !client.level.getEntitiesOfClass(Display.ItemDisplay.class, box).isEmpty();
        }
        if (own == null || own.mode() != SessionMode.BACKPACK || !hasBackDisplay) {
            subTicks++;
            if (subTicks == 30) {
                sendCommand(client, "jb backpack");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Cut 02 backpack mode/back display did not activate (own="
                                + (own == null ? "null" : own.mode())
                                + ", backDisplay="
                                + hasBackDisplay
                                + ")");
            }
            return;
        }
        sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 16;
        phase = Phase.CUT02_SHOT;
    }

    private void tickCut02Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-backpack-third-person.png");
        recordPass("02_backpack_third_person", "third-person back display + overhead cover + backpack badge", now);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_REPLACE_JB;
    }

    private void tickCut03ReplaceJb(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        int jbSlot = findHotbarSlot(player, Items.JUKEBOX);
        if (jbSlot < 0) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Carried jukebox item not found in hotbar before replace");
            }
            return;
        }
        player.getInventory().setSelectedSlot(jbSlot);
        sendCommand(client, "tp " + user + " 10000.5 150 9999.5 facing 10000.5 149.8 9997.5");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT03_WAIT_PLACED;
    }

    private void tickCut03WaitPlaced(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        if (subTicks == 0) {
            client.gameMode.useItemOn(
                    player,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(
                            new Vec3(10000.5, 150.0, 9997.5),
                            Direction.UP,
                            PLACED_BASE_POS,
                            false));
        }
        ClientJukeboxSession own = findOwnSession(JukeboxClientMod.state());
        if (!client.level.getBlockState(PLACED_JB_POS).is(Blocks.JUKEBOX)
                || own == null
                || own.mode() != SessionMode.PLACED) {
            subTicks++;
            if (subTicks == 25 || subTicks == 50) {
                int jbSlot = findHotbarSlot(player, Items.JUKEBOX);
                if (jbSlot >= 0) {
                    player.getInventory().setSelectedSlot(jbSlot);
                    client.gameMode.useItemOn(
                            player,
                            InteractionHand.MAIN_HAND,
                            new BlockHitResult(
                                    new Vec3(10000.5, 150.0, 9997.5),
                                    Direction.UP,
                                    PLACED_BASE_POS,
                                    false));
                }
            }
            if (subTicks > 90) {
                throw new IllegalStateException("Failed to place carried jukebox back at " + PLACED_JB_POS);
            }
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_FILL_HOTBAR;
    }

    private void tickCut03FillHotbar(Minecraft client) {
        for (int slot = 0; slot < 9; slot++) {
            sendCommand(client, "item replace entity " + user + " hotbar." + slot + " with minecraft:stone 1");
        }
        sendCommand(client, "tp " + user + " 10000.5 150 9999.5 facing 10000.5 148.8 9997.5");
        JukeboxClientState.ToastMessage prev = JukeboxClientMod.state().lastToast();
        prevToastAtMs = prev != null ? prev.receivedAtMs() : 0L;
        subTicks = 0;
        cut03HotbarFillTicks = 0;
        tickWait = 10;
        phase = Phase.CUT03_TOAST_WAIT;
    }

    private void tickCut03ToastWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        if (subTicks == 0) {
            for (int slot = 0; slot < 9; slot++) {
                if (player.getInventory().getItem(slot).isEmpty()) {
                    cut03HotbarFillTicks++;
                    if (cut03HotbarFillTicks > 20) {
                        throw new IllegalStateException("Hotbar did not fill 0..8 with stone");
                    }
                    tickWait = 3;
                    return;
                }
            }
            sendCommand(client, "jb backpack");
            subTicks = 1;
            return;
        }
        JukeboxClientState.ToastMessage toast = JukeboxClientMod.state().lastToast();
        if (toast == null
                || toast.receivedAtMs() <= prevToastAtMs
                || !toast.message().contains("ホットバーを開けてください")) {
            subTicks++;
            if (subTicks == 30) {
                sendCommand(client, "jb backpack");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Hotbar full toast did not arrive (lastToast="
                                + (toast == null ? "null" : toast.message())
                                + ")");
            }
            return;
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_SHOT;
    }

    private void tickCut03Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-backpack-hotbar-full-toast.png");
        recordPass("03_backpack_hotbar_full_toast", "parchment toast for hotbar-full guard", now);
        cut03ShotAtMs = now;
        clearInventoryIfNonEmpty(client, user);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_SETUP_PIG;
    }

    private void tickCut04SetupPig(Minecraft client) {
        sendCommand(client, "kill @e[tag=jb_v2_pig]");
        sendCommand(client, "fill 10001 150 9996 10002 150 9998 minecraft:glass_pane");
        sendCommand(client, "setblock 10001 150 9997 minecraft:air");
        sendCommand(client, "fill 10001 151 9996 10002 153 9998 minecraft:air");
        sendCommand(
                client,
                "summon minecraft:pig 10001.5 150 9997.5 {PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"jb_v2_pig\"]}");
        sendCommand(client, "tp " + user + " 9998.8 150 10001.4 facing 10000.0 150.75 9997.5");
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        if (findOwnSession(JukeboxClientMod.state()) == null) {
            sendCommand(client, "jb play " + TRACK1_ID);
        }
        subTicks = 0;
        tickWait = 12;
        phase = Phase.CUT04_WAIT_HEADBANG;
    }

    private void tickCut04WaitHeadbang(Minecraft client) {
        if (client.level == null) {
            return;
        }
        JukeboxClientState.ToastMessage toast = JukeboxClientMod.state().lastToast();
        long nowMs = System.currentTimeMillis();
        if ((toast != null && (nowMs - toast.receivedAtMs()) < 5_000L)
                || (cut03ShotAtMs > 0L && (nowMs - cut03ShotAtMs) < 5_000L)) {
            return;
        }
        AABB box = new AABB(10000.0, 149.0, 9995.0, 10005.0, 154.0, 10000.0);
        List<Pig> pigs = client.level.getEntitiesOfClass(Pig.class, box, p -> !p.isRemoved());
        if (pigs.isEmpty()) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Summoned pig did not appear near jukebox");
            }
            return;
        }
        Pig pig = pigs.get(0);
        if (Math.abs(pig.getXRot()) < 4.0f && subTicks < 45) {
            subTicks++;
            return;
        }
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
            aimAt(client.player, new Vec3(10000.0, 150.75, 9997.5));
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_SHOT;
    }

    private void tickCut04Shot(Minecraft client, long now) {
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
            aimAt(client.player, new Vec3(10000.0, 150.75, 9997.5));
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-mob-headbang-world.png");
        recordPass("04_mob_headbang_world", "pig headbanging in glass enclosure beside playing jukebox", now);
        sendCommand(client, "kill @e[tag=jb_v2_pig]");
        sendCommand(client, "fill 10001 150 9996 10003 150 9998 minecraft:air");
        sendCommand(client, "tp " + user + " 10005.0 150 10007.2 facing 10005.5 150.85 10002.2");
        sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
        sendCommand(client, "jb listen " + HOST_BOT);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT05_SYNC_NEAR_WAIT;
    }

    private void tickCut05SyncNearWait(Minecraft client) {
        JukeboxClientState state = JukeboxClientMod.state();
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, state);
        boolean ok =
                state.syncState().active()
                        && findOwnSession(state) == null
                        && primary != null
                        && primary.syncListen()
                        && HOST_BOT.equalsIgnoreCase(primary.syncHostName())
                        && "3D".equals(JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(primary))
                        && primary.track() != null
                        && JukeboxClientMod.coverCache().getOrLoad(primary.track().coverHash()) != null;
        if (!ok) {
            subTicks++;
            if (subTicks == 30) {
                sendCommand(client, "jb listen " + HOST_BOT);
            }
            if (subTicks > 100) {
                throw new IllegalStateException("Cut 05 3D sync listen did not become ready");
            }
            return;
        }
        sync3dObserved = true;
        aimAt(client.player, new Vec3(10005.5, 150.85, 10002.2));
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.CUT05_SHOT;
    }

    private void tickCut05Shot(Minecraft client, long now) {
        aimAt(client.player, new Vec3(10005.5, 150.85, 10002.2));
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-sync-listen-3d-near.png");
        recordPass("05_sync_listen_3d_near", "3D sync listen near " + HOST_BOT, now);
        sendCommand(client, "tp " + user + " 10075.5 150 10004.5 90 0");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT06_SYNC_FAR_WAIT;
    }

    private void tickCut06SyncFarWait(Minecraft client) {
        JukeboxClientState state = JukeboxClientMod.state();
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, state);
        LocalPlayer player = client.player;
        boolean ok =
                player != null
                        && player.getX() > 10070.0
                        && state.syncState().active()
                        && "2D".equals(state.syncState().spatialMode())
                        && primary != null
                        && primary.syncListen()
                        && "2D".equals(JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(primary));
        if (!ok) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "Cut 06 2D sync switch >48m failed (serverSpatial="
                                + state.syncState().spatialMode()
                                + ")");
            }
            return;
        }
        sync2dObserved = true;
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.CUT06_SHOT;
    }

    private void tickCut06Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-sync-listen-2d-far.png");
        recordPass("06_sync_listen_2d_far", "2D sync listen >70m from " + HOST_BOT, now);
        sendCommand(client, "jb ui");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_OPEN_UI_WAIT;
    }

    private void tickCut07OpenUiWait(Minecraft client) {
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen screen)) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "jb ui");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("JukeboxSettingsScreen did not open on /jb ui");
            }
            return;
        }
        if (screen.activeTabForTest() != 0) {
            screen.selectTabForTest(0);
        }
        JukeboxClientState state = JukeboxClientMod.state();
        if (state.library().tracks().size() < 2) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Library tab tracks did not populate");
            }
            return;
        }
        for (TrackMeta t : state.library().tracks()) {
            if (!t.coverHash().isBlank() && JukeboxClientMod.coverCache().getOrLoad(t.coverHash()) == null) {
                subTicks++;
                if (subTicks > 80) {
                    throw new IllegalStateException("Library cover texture did not finish loading");
                }
                return;
            }
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_SHOT;
    }

    private void tickCut07Shot(Minecraft client, long now) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        captureScreenshot(client, "07-ui-tab1-library.png");
        recordPass("07_ui_tab1_library", "Tab 1 Library rendered", now);
        screen.selectTabForTest(1);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT08_ALBUM_WAIT;
    }

    private void tickCut08AlbumWait(Minecraft client) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        if (JukeboxClientMod.state().library().albums().isEmpty()) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Album tab albums list is empty");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT08_SHOT;
    }

    private void tickCut08Shot(Minecraft client, long now) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        captureScreenshot(client, "08-ui-tab2-album.png");
        recordPass("08_ui_tab2_album", "Tab 2 Album rendered", now);
        screen.selectTabForTest(2);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT09_EQ_SELECT_WAIT;
    }

    private void tickCut09EqSelectWait(Minecraft client) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        if (!DefaultEqProfiles.CLUB_EDM.id()
                .equals(JukeboxClientMod.state().settings().eq().activeOwnProfile().id())) {
            int clubIdx = DefaultEqProfiles.ALL.indexOf(DefaultEqProfiles.CLUB_EDM);
            if (clubIdx < 0) {
                clubIdx = 4;
            }
            Rect cell = screen.layoutForTest().equalizer().presetButtons().get(clubIdx);
            double cx = cell.x() + cell.width() * 0.5;
            double cy = cell.y() + cell.height() * 0.5;
            screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            tickWait = 3;
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to select Club / EDM EQ preset");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT09_SHOT;
    }

    private void tickCut09Shot(Minecraft client, long now) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        captureScreenshot(client, "09-ui-tab3-eq.png");
        recordPass("09_ui_tab3_eq", "Tab 3 Equalizer with Club / EDM selected", now);
        screen.selectTabForTest(3);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT10_SYNC_TAB_WAIT;
    }

    private void tickCut10SyncTabWait(Minecraft client) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        JukeboxClientState state = JukeboxClientMod.state();
        boolean hasHostRow =
                state.syncTargets().stream().anyMatch(t -> HOST_BOT.equalsIgnoreCase(t.playerName()))
                        || state.nearbyPlaying().stream().anyMatch(n -> HOST_BOT.equalsIgnoreCase(n.ownerName()));
        if (!hasHostRow) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Tab 4 sync list missing " + HOST_BOT);
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT10_SHOT;
    }

    private void tickCut10Shot(Minecraft client, long now) {
        captureScreenshot(client, "10-ui-tab4-sync-settings.png");
        recordPass("10_ui_tab4_sync_settings", "Tab 4 Sync & Settings with " + HOST_BOT + " visible", now);
        closeCurrentScreen(client);
        client.gui.setScreen(new SoundOptionsScreen(null, client.options));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT11_SOUND_OPTIONS_WAIT;
    }

    private void tickCut11SoundOptionsWait(Minecraft client) {
        if (!(client.gui.screen() instanceof SoundOptionsScreen soundScreen)) {
            throw new IllegalStateException("SoundOptionsScreen did not open");
        }
        boolean scrolledList = false;
        for (GuiEventListener child : soundScreen.children()) {
            if (child instanceof AbstractSelectionList<?> list) {
                list.setScrollAmount(10_000.0);
                scrolledList = true;
            }
        }
        if (!scrolledList) {
            for (int i = 0; i < 30; i++) {
                soundScreen.mouseScrolled(soundScreen.width * 0.5, soundScreen.height * 0.5, 0.0, -10.0);
            }
        }
        moveCursorTo(client, soundScreen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT11_SHOT;
    }

    private void tickCut11Shot(Minecraft client, long now) {
        captureScreenshot(client, "11-sound-options-sliders.png");
        recordPass("11_sound_options_sliders", "Vanilla SoundOptionsScreen Jukebox sliders", now);
        closeCurrentScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT12_TAB_OVERLAY_WAIT;
    }

    private void tickCut12TabOverlayWait(Minecraft client) {
        Map<UUID, ListeningEntry> roster = JukeboxClientMod.state().tabRosterSnapshot();
        boolean hasSelf = false;
        boolean hasHost = false;
        boolean coversReady = true;
        for (ListeningEntry entry : roster.values()) {
            if (user.equalsIgnoreCase(entry.listenerName())) {
                hasSelf = true;
            }
            if (HOST_BOT.equalsIgnoreCase(entry.listenerName())) {
                hasHost = true;
            }
            if (!entry.coverHash().isBlank()
                    && JukeboxClientMod.coverCache().getOrLoad(entry.coverHash()) == null) {
                coversReady = false;
            }
        }
        if (!hasSelf || !hasHost || !coversReady) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "TAB roster missing both players/covers (size="
                                + roster.size()
                                + ", self="
                                + hasSelf
                                + ", host="
                                + hasHost
                                + ", coversReady="
                                + coversReady
                                + ")");
            }
            return;
        }
        tabRosterCountObserved = roster.size();
        client.options.keyPlayerList.setDown(true);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT12_SHOT;
    }

    private void tickCut12Shot(Minecraft client, long now) {
        client.options.keyPlayerList.setDown(true);
        captureScreenshot(client, "12-tab-overlay-multiplayer.png");
        recordPass(
                "12_tab_overlay_multiplayer",
                "TAB overlay with " + user + " and " + HOST_BOT + " chips (roster=" + tabRosterCountObserved + ")",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT13_UNLISTEN_AND_PLAY;
    }

    private void tickCut13UnlistenAndPlay(Minecraft client) {
        client.options.keyPlayerList.setDown(false);
        if (subTicks == 0) {
            sendCommand(client, "jb unlisten");
            sendCommand(client, "tp " + user + " 10000.5 150 10000.5 facing 10000.5 150.5 9997.5");
            sendCommand(client, "jb play " + TRACK1_ID);
            sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:music_disc_cat 1");
            if (client.player != null) {
                client.player.getInventory().setSelectedSlot(0);
            }
            subTicks = 1;
            tickWait = 6;
            return;
        }
        JukeboxClientState state = JukeboxClientMod.state();
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, state);
        LocalPlayer player = client.player;
        boolean ready =
                !state.syncState().active()
                        && primary != null
                        && JukeboxClientMod.audioEngine().isOwn(primary)
                        && primary.mode() == SessionMode.PLACED
                        && player != null
                        && player.getMainHandItem().is(Items.MUSIC_DISC_CAT);
        if (!ready) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Cut 13 pre-interrupt placed playback/disc not ready");
            }
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT13_INSERT_DISC;
    }

    private void tickCut13InsertDisc(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        player.getInventory().setSelectedSlot(0);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10000.5, 150.5, 9997.5),
                        Direction.SOUTH,
                        PLACED_JB_POS,
                        false));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT13_DISC_WAIT;
    }

    private void tickCut13DiscWait(Minecraft client) {
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, JukeboxClientMod.state());
        if (primary == null || primary.mode() != SessionMode.VANILLA_DISC) {
            subTicks++;
            if (subTicks == 25) {
                tickCut13InsertDisc(client);
            }
            if (subTicks > 80) {
                throw new IllegalStateException("VANILLA_DISC interrupt did not activate");
            }
            return;
        }
        vanillaDiscObserved = true;
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 30;
        phase = Phase.CUT13_SHOT;
    }

    private void tickCut13Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "13-vanilla-disc-interrupt-hud.png");
        recordPass("13_vanilla_disc_interrupt_hud", "VANILLA_DISC interrupt HUD (Minecraft Disc (EQ有効))", now);
        sendCommand(client, "jb stop");
        clearInventoryIfNonEmpty(client, user);
        sendCommand(client, "jb fallback");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT14_FALLBACK_WAIT;
    }

    private void tickCut14FallbackWait(Minecraft client) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> chest)
                || !chest.getTitle().getString().contains("Jukebox")) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "jb fallback");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Fallback 54-slot Chest GUI did not open");
            }
            return;
        }
        fallbackGuiObserved = true;
        clearClientChat(client);
        clearVanillaToasts(client);
        moveCursorTo(client, chest, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT14_SHOT;
    }

    private void tickCut14Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "14-fallback-chest-gui.png");
        recordPass("14_fallback_chest_gui", "Paper 54-slot non-MOD fallback Chest GUI", now);
        closeCurrentScreen(client);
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
        recordPass("cleanup_and_verify", "14 screenshots verified (>10KB) and arena cleaned", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private static JukeboxSettingsScreen requireJukeboxScreen(Minecraft client) {
        if (client.gui.screen() instanceof JukeboxSettingsScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected JukeboxSettingsScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private ClientJukeboxSession findSessionByOwner(String ownerName) {
        for (ClientJukeboxSession s : JukeboxClientMod.state().sessions()) {
            if (!s.syncListen() && ownerName.equalsIgnoreCase(s.ownerName())) {
                return s;
            }
        }
        return null;
    }

    private ClientJukeboxSession findOwnSession(JukeboxClientState state) {
        for (ClientJukeboxSession s : state.sessions()) {
            if (JukeboxClientMod.audioEngine().isOwn(s)) {
                return s;
            }
        }
        return null;
    }

    private static int findHotbarSlot(LocalPlayer player, Item item) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                return i;
            }
        }
        return -1;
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
        LOG.error("clientBot jukebox-v2 failed at phase={}: {}", phase, msg, t);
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
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("jb unlisten");
                client.getConnection().sendCommand("jb stop");
                client.getConnection().sendCommand("kill @e[tag=jb_v2_pig]");
                client.getConnection().sendCommand("fill 10001 150 9996 10003 150 9998 minecraft:air");
                client.getConnection().sendCommand("setblock 10000 150 9997 minecraft:air");
                client.getConnection().sendCommand("setblock 10004 150 10002 minecraft:air");
                client.getConnection().sendCommand("forceload remove 10070 9998 10080 10010");
                client.getConnection().sendCommand("fill 10072 149 10001 10078 155 10007 minecraft:air");
                client.getConnection().sendCommand("clear " + user);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        if (player == null) {
            return;
        }
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) -(Math.atan2(dy, horiz) * (180.0 / Math.PI));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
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

    private void captureScreenshot(Minecraft client, String fileName) {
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
        sb.append("    \"hostDetected\": ").append(hostDetected).append(",\n");
        sb.append("    \"sync3dObserved\": ").append(sync3dObserved).append(",\n");
        sb.append("    \"sync2dObserved\": ").append(sync2dObserved).append(",\n");
        sb.append("    \"tabRosterCountObserved\": ").append(tabRosterCountObserved).append(",\n");
        sb.append("    \"vanillaDiscObserved\": ").append(vanillaDiscObserved).append(",\n");
        sb.append("    \"fallbackGuiObserved\": ").append(fallbackGuiObserved).append(",\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append("\n");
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
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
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

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearInventoryIfNonEmpty(Minecraft client, String targetUser) {
        LocalPlayer player = client != null ? client.player : null;
        if (player == null) {
            return;
        }
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            if (!player.getInventory().getItem(i).isEmpty()) {
                sendCommand(client, "clear " + targetUser);
                return;
            }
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

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
