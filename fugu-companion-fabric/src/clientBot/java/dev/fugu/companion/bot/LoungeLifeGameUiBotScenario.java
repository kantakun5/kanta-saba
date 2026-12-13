package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.lounge.LifeGameAction;
import dev.fugu.companion.client.lounge.LifeGameClientState;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath.FullLayout;
import dev.fugu.companion.client.lounge.LifeGameSnapshot;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.NodeView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.fabric.client.lounge.FuguLifeGameScreen;
import dev.fugu.companion.fabric.client.lounge.LoungeNetworking;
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
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-235 §5-4 real-client OpenGL evidence scenario ({@code lounge-lifegame-ui}) for the 3D Fugu Life
 * board game table and {@link FuguLifeGameScreen} with two human players ({@code fugubot1} +
 * {@code fugubot2}) and an AI Bot.
 */
public final class LoungeLifeGameUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 400_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final int EXPECTED_SCREENSHOTS = 7;
    private static final String PEER_USER = "fugubot2";

    private static final BlockPos TABLE_SUPPORT_POS = new BlockPos(10003, 149, 10002);

    private enum Phase {
        JOIN_AND_PREPARE,
        GIVE_TABLE_SEND,
        GIVE_TABLE_WAIT,
        PLACE_TABLE,
        PLACE_TABLE_WAIT,
        WORLD_SHOT_WAIT,
        WORLD_SHOT,
        WAIT_PEER_JOIN,
        OPEN_UI_SEND,
        OPEN_UI_WAIT,
        LOBBY_CONFIGURE,
        LOBBY_SHOT_WAIT,
        LOBBY_SHOT,
        START_MATCH,
        WAIT_MATCH_ACTIVE,
        FULL_MAP_HOVER_WAIT,
        FULL_MAP_HOVER_SHOT,
        COMPACT_MODE_WAIT,
        COMPACT_MODE_SHOT,
        PLAY_MATCH,
        COMPARE_TAB_WAIT,
        COMPARE_TAB_SHOT,
        SETTLEMENT_WAIT,
        SETTLEMENT_SHOT,
        CLOSE_IDEMPOTENCY_VERIFY,
        CLEANUP_TABLE,
        DISCONNECT_SEND,
        DISCONNECT_VERIFY,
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
    private int packWaitTicks;
    private boolean packAccepted;
    private int packReloadWaitTicks = 0;
    private boolean lifeModeSent;
    private boolean arenaConfirmed;
    private boolean tablePlaced;
    private boolean tableReadyFlagWritten;
    private boolean peerJoined;
    private String tableInstallId = "";

    private int actionCooldownTicks = 0;
    private String lastActedKey = "";
    private int sameKeyStallTicks = 0;
    private boolean shot5Captured;
    private boolean shot6Captured;
    private int choiceShotWaitTicks = 0;
    private boolean goalPredictedSent;
    private boolean startSent;

    private boolean disconnectingForVerification;
    private boolean disconnectCheckPending;
    private boolean finished;
    private int failFlushTicks = -1;
    private int overlayCooldownTicks = 0;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LoungeLifeGameUiBotScenario(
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
        if (phase == Phase.DISCONNECT_VERIFY) {
            subTicks++;
            if (disconnectCheckPending) {
                tickDisconnectVerify(client);
            } else if (subTicks > 200) {
                failAndStop(client, new IllegalStateException(
                        "DISCONNECT event never fired after explicit disconnect"));
            }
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
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            if (hasActiveOverlay(client)) {
                overlayCooldownTicks = 35;
                return;
            }
            if (overlayCooldownTicks > 0) {
                overlayCooldownTicks--;
                clearVanillaToasts(client);
                return;
            }
            if (!"lounge-lifegame-ui".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (actionCooldownTicks > 0) {
                actionCooldownTicks--;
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
        if (disconnectingForVerification) {
            disconnectCheckPending = true;
            return;
        }
        if (finished) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case GIVE_TABLE_SEND -> {
                sendCommand(client, "lounge admin give " + user + " lifegame");
                subTicks = 0;
                phase = Phase.GIVE_TABLE_WAIT;
            }
            case GIVE_TABLE_WAIT -> tickGiveTableWait(client, now);
            case PLACE_TABLE -> tickPlaceTable(client);
            case PLACE_TABLE_WAIT -> tickPlaceTableWait(client, now);
            case WORLD_SHOT_WAIT -> tickWorldShotWait(client);
            case WORLD_SHOT -> tickWorldShot(client, now);
            case WAIT_PEER_JOIN -> tickWaitPeerJoin(client, now);
            case OPEN_UI_SEND -> {
                sendCommand(client, "lounge lifegame open");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.OPEN_UI_WAIT;
            }
            case OPEN_UI_WAIT -> tickOpenUiWait(client);
            case LOBBY_CONFIGURE -> tickLobbyConfigure(client, now);
            case LOBBY_SHOT_WAIT -> tickLobbyShotWait(client);
            case LOBBY_SHOT -> tickLobbyShot(client, now);
            case START_MATCH -> tickStartMatch(client);
            case WAIT_MATCH_ACTIVE -> tickWaitMatchActive(client, now);
            case FULL_MAP_HOVER_WAIT -> tickFullMapHoverWait(client);
            case FULL_MAP_HOVER_SHOT -> tickFullMapHoverShot(client, now);
            case COMPACT_MODE_WAIT -> tickCompactModeWait(client);
            case COMPACT_MODE_SHOT -> tickCompactModeShot(client, now);
            case PLAY_MATCH -> tickPlayMatch(client, now);
            case COMPARE_TAB_WAIT -> tickCompareTabWait(client);
            case COMPARE_TAB_SHOT -> tickCompareTabShot(client, now);
            case SETTLEMENT_WAIT -> tickSettlementWait(client);
            case SETTLEMENT_SHOT -> tickSettlementShot(client, now);
            case CLOSE_IDEMPOTENCY_VERIFY -> tickCloseIdempotencyVerify(client, now);
            case CLEANUP_TABLE -> tickCleanupTable(client);
            case DISCONNECT_SEND -> tickDisconnectSend(client);
            case DISCONNECT_VERIFY -> {}
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        if (!arenaConfirmed) {
            boolean nearArena =
                    Math.abs(player.getX() - ARENA_X) < 15.0
                            && Math.abs(player.getZ() - ARENA_Z) < 15.0;
            boolean hasKit = player.getInventory().getItem(0).is(Items.DIAMOND_SWORD);
            if ((!nearArena || !hasKit) && subTicks < 60) {
                subTicks++;
                return;
            }
            arenaConfirmed = true;
            subTicks = 0;
        }
        if (!packAccepted && packWaitTicks < 45) {
            packWaitTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Failed to enter LIFE mode");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "fugujobs grant " + user + " 500000");
        subTicks = 0;
        tickWait = 12;
        phase = Phase.GIVE_TABLE_SEND;
    }

    private void tickGiveTableWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.POLISHED_BLACKSTONE_SLAB);
        if (slot < 0) {
            subTicks++;
            if (subTicks == 80) {
                sendCommand(client, "lounge admin give " + user + " lifegame");
            }
            if (subTicks > 240) {
                throw new IllegalStateException(
                        "LifeGame Table item (polished_blackstone_slab) not received after /lounge admin give");
            }
            return;
        }
        recordPass("give_lifegame_table", "slot=" + slot, now);
        sendCommand(client, "tp " + user + " 10000.5 150 10002.5 facing 10003.5 149.5 10002.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.PLACE_TABLE;
    }

    private void tickPlaceTable(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for lifegame table placement");
        }
        int slot = findHotbarSlot(player, Items.POLISHED_BLACKSTONE_SLAB);
        if (slot < 0) {
            throw new IllegalStateException("LifeGame Table item missing before placement");
        }
        player.getInventory().setSelectedSlot(slot);
        clearClientChat(client);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10003.5, 150.0, 10002.5),
                        Direction.UP,
                        TABLE_SUPPORT_POS,
                        false));
        subTicks = 0;
        phase = Phase.PLACE_TABLE_WAIT;
    }

    private void tickPlaceTableWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.POLISHED_BLACKSTONE_SLAB);
        if (slot >= 0) {
            subTicks++;
            if (subTicks == 40 && client.gameMode != null) {
                player.getInventory().setSelectedSlot(slot);
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(
                                new Vec3(10003.5, 150.0, 10002.5),
                                Direction.UP,
                                TABLE_SUPPORT_POS,
                                false));
            }
            if (subTicks > 300) {
                throw new IllegalStateException("LifeGame Table item was not consumed on placement");
            }
            return;
        }
        tablePlaced = true;
        recordPass("place_lifegame_table", "placed at 10003,150,10002", now);
        player.getInventory().setSelectedSlot(8);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "setblock 10000 150 10005 minecraft:smooth_stone");
        sendCommand(client, "setblock 10000 151 10005 minecraft:smooth_stone");
        sendCommand(client, "setblock 10001 150 10005 minecraft:smooth_stone");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.WORLD_SHOT_WAIT;
    }

    private void tickWorldShotWait(Minecraft client) {
        if (subTicks == 0) {
            sendCommand(client, "tp " + user + " 10000.5 152.0 10005.5 facing 10003.6 150.3 10002.5");
        }
        if (subTicks == 10) {
            clearClientChat(client);
        }
        subTicks++;
        if (subTicks >= 16) {
            subTicks = 0;
            phase = Phase.WORLD_SHOT;
        }
    }

    private void tickWorldShot(Minecraft client, long now) throws IOException {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        if (!hasServerPackLoaded(client) && packReloadWaitTicks < 120) {
            packReloadWaitTicks++;
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        packReloadWaitTicks = 0;
        captureScreenshot(client, "01-lifegame-3d-table-world.png");
        recordPass(
                "world_3d_table_shot",
                "packAccepted=" + packAccepted + ",serverPackLoaded=" + hasServerPackLoaded(client),
                now);

        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("lifegame-table-ready.flag"),
                "user=" + user + "\nplacedAtMs=" + now + "\n",
                StandardCharsets.UTF_8);
        tableReadyFlagWritten = true;
        subTicks = 0;
        phase = Phase.WAIT_PEER_JOIN;
    }

    private void tickWaitPeerJoin(Minecraft client, long now) {
        Path dir = resolveOutDir(client);
        boolean peerFlag = Files.isRegularFile(dir.resolve("peer-joined.flag"));
        if (peerFlag) {
            peerJoined = true;
            recordPass("peer_joined_flag", "peer=" + PEER_USER, now);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.OPEN_UI_SEND;
            return;
        }
        subTicks++;
        if (subTicks > 1200) {
            throw new IllegalStateException("Timed out waiting for " + PEER_USER + " peer-joined.flag");
        }
    }

    private void tickOpenUiWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguLifeGameScreen screen) {
            LifeGameSnapshot snap = screen.currentSnapshot();
            if (snap.open() && !snap.installId().isEmpty()) {
                tableInstallId = snap.installId();
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 4;
                phase = Phase.LOBBY_CONFIGURE;
                return;
            }
        }
        subTicks++;
        if (subTicks == 60) {
            sendCommand(client, "lounge lifegame open");
        } else if (subTicks == 120) {
            sendCommand(client, "lounge menu");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("FuguLifeGameScreen did not open");
        }
    }

    private void tickLobbyConfigure(Minecraft client, long now) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        int gen = (int) screen.closeGuard().generation();

        // Step 1: Host must join a seat first because canConfigureLobby requires a seated player.
        if (snap.viewerSeatIndex() < 0) {
            if (actionCooldownTicks == 0) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.joinSeat(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, -1));
                actionCooldownTicks = 10;
            }
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException("Host failed to join LifeGame lobby seat");
            }
            return;
        }

        // Step 2: Configure SHORT_36 course.
        if (!"SHORT_36".equalsIgnoreCase(snap.course())) {
            if (actionCooldownTicks == 0) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.setCourse(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 0));
                actionCooldownTicks = 10;
            }
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException("Failed to set course=SHORT_36");
            }
            return;
        }

        // Step 3: Configure LIGHT rate tier (1 = +-1,000C).
        if (snap.rateTier() != 1) {
            if (actionCooldownTicks == 0) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.setRateTier(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 1));
                actionCooldownTicks = 10;
            }
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException("Failed to set rateTier=1 (LIGHT)");
            }
            return;
        }

        // Step 4: Add an AI Bot (0 = STEADY).
        int humanCount = 0;
        int botCount = 0;
        for (SeatView s : snap.seats()) {
            if (s.occupied()) {
                if (s.bot()) botCount++;
                else humanCount++;
            }
        }
        if (botCount < 1) {
            if (actionCooldownTicks == 0) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.addBot(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 0));
                actionCooldownTicks = 10;
            }
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException("Failed to add AI Bot in lobby");
            }
            return;
        }

        // Step 5: Enable Fast Bot mode for snappy turn progression.
        if (!snap.fastBotMode()) {
            if (actionCooldownTicks == 0) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.toggleFastBot(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen));
                actionCooldownTicks = 10;
            }
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException("Failed to toggle fastBotMode=true");
            }
            return;
        }

        if (humanCount < 2) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Expected 2 humans in lobby, saw humanCount=" + humanCount);
            }
            return;
        }

        peerJoined = true;
        recordPass(
                "lobby_configured",
                "course=" + snap.course() + ",rateTier=" + snap.rateTier()
                        + ",humans=" + humanCount + ",bots=" + botCount + ",fastBot=" + snap.fastBotMode(),
                now);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.LOBBY_SHOT_WAIT;
    }

    private void tickLobbyShotWait(Minecraft client) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        subTicks++;
        if (subTicks >= 6) {
            subTicks = 0;
            phase = Phase.LOBBY_SHOT;
        }
    }

    private void tickLobbyShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-lifegame-lobby.png");
        recordPass("lobby_shot", "installId=" + tableInstallId, now);
        subTicks = 0;
        phase = Phase.START_MATCH;
    }

    private void tickStartMatch(Minecraft client) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if (!"LOBBY".equalsIgnoreCase(snap.phase())) {
            subTicks = 0;
            phase = Phase.WAIT_MATCH_ACTIVE;
            return;
        }
        int gen = (int) screen.closeGuard().generation();
        SeatView viewer = findViewerSeat(snap);
        if (viewer != null && !viewer.ready()) {
            if (actionCooldownTicks == 0) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.readyToggle(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen));
                actionCooldownTicks = 10;
            }
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException("Host failed to become ready in lobby");
            }
            return;
        }
        if (!snap.canStart()) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Peer did not re-ready so canStart remained false");
            }
            return;
        }
        if (actionCooldownTicks == 0) {
            if (LoungeNetworking.sendLifeGameAction(LifeGameAction.startMatch(
                    snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen))) {
                startSent = true;
                actionCooldownTicks = 15;
                subTicks = 0;
                phase = Phase.WAIT_MATCH_ACTIVE;
            }
        }
    }

    private void tickWaitMatchActive(Minecraft client, long now) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        String p = snap.phase().trim().toUpperCase(Locale.ROOT);
        if (!"LOBBY".equals(p) && !"LOCKING".equals(p) && snap.viewerInConfirmedMatch()) {
            if (screen.isBackToMenuEnabled()) {
                throw new IllegalStateException(
                        "isBackToMenuEnabled() must be false during confirmed LifeGame match");
            }
            recordPass("confirmed_match_back_guard", "phase=" + p + ",isBackToMenuEnabled=false", now);
            screen.setCompactMode(false);
            screen.selectTab(0);
            hoverNodeOnMap(client, screen, snap);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.FULL_MAP_HOVER_WAIT;
            return;
        }
        subTicks++;
        if (subTicks > 500) {
            SeatView viewerSeatForDiag = findViewerSeat(snap);
            StringBuilder seatSummary = new StringBuilder();
            for (SeatView s : snap.seats()) {
                if (seatSummary.length() > 0) {
                    seatSummary.append(';');
                }
                seatSummary
                        .append(s.seatIndex())
                        .append(":occupied=")
                        .append(s.occupied())
                        .append(",human=")
                        .append(s.human())
                        .append(",ready=")
                        .append(s.ready());
            }
            throw new IllegalStateException(
                    "LifeGame match did not transition to PLAYING (phase=" + p
                            + ",canStart=" + snap.canStart()
                            + ",viewerSeat=" + snap.viewerSeatIndex()
                            + ",viewerReady=" + (viewerSeatForDiag != null && viewerSeatForDiag.ready())
                            + ",banner=" + snap.statusBanner()
                            + ",eventKind=" + snap.lastEventKind()
                            + ",seats=[" + seatSummary + "])");
        }
        if ("LOBBY".equals(p) && subTicks > 0 && subTicks % 25 == 0 && actionCooldownTicks == 0) {
            int gen = (int) screen.closeGuard().generation();
            SeatView viewer = findViewerSeat(snap);
            if (viewer != null && !viewer.ready()) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.readyToggle(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen));
                actionCooldownTicks = 12;
            } else if (snap.canStart()) {
                if (LoungeNetworking.sendLifeGameAction(LifeGameAction.startMatch(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen))) {
                    startSent = true;
                }
                actionCooldownTicks = 20;
            }
        }
    }

    private void tickFullMapHoverWait(Minecraft client) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if ("SPINNING".equalsIgnoreCase(snap.phase())) {
            return;
        }
        hoverNodeOnMap(client, screen, snap);
        subTicks++;
        if (subTicks >= 6) {
            subTicks = 0;
            phase = Phase.FULL_MAP_HOVER_SHOT;
        }
    }

    private void tickFullMapHoverShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if ("SPINNING".equalsIgnoreCase(snap.phase())) {
            return;
        }
        hoverNodeOnMap(client, screen, snap);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-lifegame-full-map.png");
        recordPass("full_map_hover_shot", "nodes=" + snap.nodes().size(), now);

        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        screen.setCompactMode(true);
        sendCommand(client, "tp " + user + " 10000.5 152.0 10005.5 facing 10003.6 149.6 10002.5");
        subTicks = 0;
        tickWait = 10;
        phase = Phase.COMPACT_MODE_WAIT;
    }

    private void tickCompactModeWait(Minecraft client) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if (!screen.isCompactMode() || screen.isServerClosed() || !snap.open() || snap.viewerSeatIndex() < 0) {
            throw new IllegalStateException(
                    "Compact mode must preserve screen and seat without sending CLOSE_UI");
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearClientChat(client);
        subTicks++;
        if (subTicks >= 6) {
            subTicks = 0;
            phase = Phase.COMPACT_MODE_SHOT;
        }
    }

    private void tickCompactModeShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        if (!screen.isCompactMode() || screen.isServerClosed()) {
            throw new IllegalStateException("Compact mode lost screen before screenshot");
        }
        if (!hasServerPackLoaded(client) && packReloadWaitTicks < 120) {
            packReloadWaitTicks++;
            return;
        }
        clearVanillaToasts(client);
        packReloadWaitTicks = 0;
        captureScreenshot(client, "04-lifegame-compact-3d-view.png");
        recordPass("compact_mode_shot", "compactMode=true,seat=" + screen.currentSnapshot().viewerSeatIndex(), now);

        screen.setCompactMode(false);
        screen.selectTab(0);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PLAY_MATCH;
    }

    private void tickPlayMatch(Minecraft client, long now) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        String gamePhase = snap.phase().trim().toUpperCase(Locale.ROOT);

        if ("SETTLEMENT".equals(gamePhase)) {
            if (!shot6Captured) {
                screen.setCompactMode(false);
                screen.selectTab(1);
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                phase = Phase.COMPARE_TAB_WAIT;
                return;
            }
            screen.setCompactMode(false);
            screen.selectTab(0);
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            subTicks = 0;
            tickWait = 10;
            phase = Phase.SETTLEMENT_WAIT;
            return;
        }

        if ("SPINNING".equals(gamePhase) || "MOVING".equals(gamePhase) || "LOCKING".equals(gamePhase)) {
            return;
        }

        int gen = (int) screen.closeGuard().generation();
        if (snap.viewerSeatIndex() >= 0 && snap.canPredictHighLow() && !goalPredictedSent && actionCooldownTicks == 0) {
            boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.goalPredictHighLow(
                    snap.installId(),
                    snap.matchGeneration(),
                    snap.stateVersion(),
                    snap.nextPredictTurnSeq(),
                    gen,
                    true));
            if (sent) {
                goalPredictedSent = true;
                actionCooldownTicks = 6;
                return;
            }
        }

        int viewerSeat = snap.viewerSeatIndex();
        if (viewerSeat < 0 || snap.currentSeatIndex() != viewerSeat) {
            return;
        }

        // Capture Shot 5 on the first interactive choice phase (BRANCH/CAREER/OPTION/PARTY_MINIGAME).
        if (!shot5Captured && isChoicePhase(gamePhase) && !snap.options().isEmpty()) {
            screen.setCompactMode(false);
            screen.selectTab(0);
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            choiceShotWaitTicks++;
            if (choiceShotWaitTicks < 6 || hasActiveOverlay(client) || overlayCooldownTicks > 0) {
                if (hasActiveOverlay(client)) {
                    overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
                }
                return;
            }
            clearVanillaToasts(client);
            captureScreenshot(client, "05-lifegame-event-choice.png");
            shot5Captured = true;
            recordPass("event_choice_shot", "phase=" + gamePhase + ",options=" + snap.options().size(), now);
            actionCooldownTicks = 4;
            return;
        }

        // Capture Shot 6 on the Compare tab (tab 1) right after Shot 5 once back in TURN_READY.
        if (shot5Captured && !shot6Captured && "TURN_READY".equals(gamePhase)) {
            screen.setCompactMode(false);
            screen.selectTab(1);
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            subTicks = 0;
            phase = Phase.COMPARE_TAB_WAIT;
            return;
        }

        String stateKey = gamePhase + ":" + snap.stateVersion() + ":" + snap.turnSeq();
        if (stateKey.equals(lastActedKey)) {
            sameKeyStallTicks++;
            if (sameKeyStallTicks < 40) {
                return;
            }
        } else {
            sameKeyStallTicks = 0;
        }
        if (actionCooldownTicks > 0) {
            return;
        }

        switch (gamePhase) {
            case "TURN_READY" -> {
                if (snap.canSpin()) {
                    boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.spinWheel(
                            snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen));
                    if (sent) {
                        lastActedKey = stateKey;
                        sameKeyStallTicks = 0;
                        actionCooldownTicks = 6;
                    }
                }
            }
            case "BRANCH_CHOICE" -> {
                boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.chooseBranch(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 0, ""));
                if (sent) {
                    lastActedKey = stateKey;
                    sameKeyStallTicks = 0;
                    actionCooldownTicks = 6;
                }
            }
            case "CAREER_CHOICE", "OPTION_CHOICE", "PARTY_MINIGAME" -> {
                boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.chooseOption(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 0));
                if (sent) {
                    lastActedKey = stateKey;
                    sameKeyStallTicks = 0;
                    actionCooldownTicks = 6;
                }
            }
            default -> {}
        }
    }

    private void tickCompareTabWait(Minecraft client) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        screen.selectTab(1);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        subTicks++;
        if (subTicks >= 6) {
            subTicks = 0;
            phase = Phase.COMPARE_TAB_SHOT;
        }
    }

    private void tickCompareTabShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-lifegame-compare-tab.png");
        shot6Captured = true;
        recordPass("compare_tab_shot", "activeTab=" + screen.activeTab(), now);

        screen.selectTab(0);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        subTicks = 0;
        if ("SETTLEMENT".equalsIgnoreCase(screen.currentSnapshot().phase())) {
            tickWait = 8;
            phase = Phase.SETTLEMENT_WAIT;
        } else {
            tickWait = 2;
            phase = Phase.PLAY_MATCH;
        }
    }

    private void tickSettlementWait(Minecraft client) {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        screen.setCompactMode(false);
        screen.selectTab(0);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        if (!"SETTLEMENT".equalsIgnoreCase(snap.phase())) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Expected SETTLEMENT phase before settlement shot");
            }
            return;
        }
        subTicks++;
        if (subTicks >= 8) {
            subTicks = 0;
            phase = Phase.SETTLEMENT_SHOT;
        }
    }

    private void tickSettlementShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        if (!shot5Captured) {
            throw new IllegalStateException("Did not capture 05-lifegame-event-choice.png before SETTLEMENT");
        }
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        LifeGameSnapshot snap = screen.currentSnapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "07-lifegame-settlement.png");
        recordPass("settlement_shot", "phase=" + snap.phase() + ",rateTier=" + snap.rateTier(), now);
        subTicks = 0;
        phase = Phase.CLOSE_IDEMPOTENCY_VERIFY;
    }

    private void tickCloseIdempotencyVerify(Minecraft client, long now) throws IOException {
        FuguLifeGameScreen screen = requireLifeGameScreen(client);
        // Verify idempotent onClose(): calling onClose() twice never throws or emits duplicate CLOSE_UI.
        screen.onClose();
        screen.onClose();
        if (client.gui.screen() instanceof FuguLifeGameScreen) {
            throw new IllegalStateException("FuguLifeGameScreen remained open after onClose()");
        }
        if (screen.closeGuard().tryClaimCloseNotification()) {
            throw new IllegalStateException("LoungeScreenCloseGuard must remain claimed after onClose()");
        }
        recordPass("close_idempotency", "onCloseTwiceIdempotent=true", now);

        writeHostStopFlag(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CLEANUP_TABLE;
    }

    private void tickCleanupTable(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "tp " + user + " 10001.2 150.0 10002.5");
        sendCommand(client, "lounge lifegame leave");
        sendCommand(client, "lounge remove near");
        sendCommand(client, "setblock 10000 150 10005 minecraft:air");
        sendCommand(client, "setblock 10000 151 10005 minecraft:air");
        sendCommand(client, "setblock 10001 150 10005 minecraft:air");
        sendCommand(client, "clear " + user);
        tablePlaced = false;
        subTicks = 0;
        tickWait = 12;
        phase = Phase.DISCONNECT_SEND;
    }

    private void tickDisconnectSend(Minecraft client) {
        if (screenshots.size() != EXPECTED_SCREENSHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SCREENSHOTS + " screenshots before disconnect, recorded "
                            + screenshots.size());
        }
        recordPass("cleanup", "screenshots=" + screenshots.size(), System.currentTimeMillis());
        disconnectingForVerification = true;
        disconnectCheckPending = false;
        subTicks = 0;
        phase = Phase.DISCONNECT_VERIFY;
        try {
            if (client.getConnection() != null
                    && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection()
                        .disconnect(Component.literal("clientBot lounge-lifegame-ui finished"));
            }
        } catch (Throwable ignored) {
        }
    }

    private void tickDisconnectVerify(Minecraft client) {
        LifeGameSnapshot cur = LifeGameClientState.get().current();
        boolean cleared = cur == null || (!cur.open() && cur.installId().isEmpty());
        if (!cleared) {
            if (subTicks > 200) {
                failAndStop(client, new IllegalStateException(
                        "LifeGameClientState not cleared after DISCONNECT: open="
                                + cur.open() + ", installId=" + cur.installId()));
            }
            return;
        }
        long now = System.currentTimeMillis();
        recordPass("disconnect_state_clear", "lifeGameCleared=true", now);
        finished = true;
        phase = Phase.DONE;
        try {
            writeReport("PASS", null, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        shutdownClient(client);
    }

    private static boolean isChoicePhase(String phase) {
        return "BRANCH_CHOICE".equals(phase)
                || "CAREER_CHOICE".equals(phase)
                || "OPTION_CHOICE".equals(phase)
                || "PARTY_MINIGAME".equals(phase);
    }

    private static void hoverNodeOnMap(Minecraft client, FuguLifeGameScreen screen, LifeGameSnapshot snap) {
        List<NodeView> nodes = snap.nodes();
        if (nodes.isEmpty()) {
            return;
        }
        int sw = Math.max(240, screen.width);
        int sh = Math.max(150, screen.height);
        FullLayout fl = LifeGameLayoutMath.computeFullLayout(sw, sh);
        Rect cw = fl.contentWell();
        Rect mapR = new Rect(cw.x() + 2, cw.y() + 2, cw.w() - 4, cw.h() - 4);
        int headerH = 16;
        Rect plot = new Rect(
                mapR.x() + 6,
                mapR.y() + headerH + 4,
                Math.max(20, mapR.w() - 12),
                Math.max(20, mapR.h() - headerH - 8));
        NodeView target = nodes.get(Math.min(3, nodes.size() - 1));
        int sx = plot.x() + (int) Math.round(target.u() * plot.w());
        int sy = plot.y() + (int) Math.round(target.v() * plot.h());
        moveMouseToGuiPos(client, screen, sx, sy);
    }

    private static boolean hasServerPackLoaded(Minecraft client) {
        if (client == null || client.getResourcePackRepository() == null) {
            return false;
        }
        var selectedIds = client.getResourcePackRepository().getSelectedIds();
        if (selectedIds == null) {
            return false;
        }
        for (String id : selectedIds) {
            if (id != null && id.startsWith("server/")) {
                return true;
            }
        }
        return false;
    }

    private static SeatView findViewerSeat(LifeGameSnapshot snap) {
        if (snap == null || snap.viewerSeatIndex() < 0) {
            return null;
        }
        for (SeatView s : snap.seats()) {
            if (s.seatIndex() == snap.viewerSeatIndex() && s.occupied()) {
                return s;
            }
        }
        return null;
    }

    private FuguLifeGameScreen requireLifeGameScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguLifeGameScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguLifeGameScreen at phase=" + phase + ", actual=" + client.gui.screen());
    }

    private static LocalPlayer requirePlayer(Minecraft client) {
        if (client.player == null) {
            throw new IllegalStateException("LocalPlayer is null");
        }
        return client.player;
    }

    private static int findHotbarSlot(LocalPlayer player, Item target) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(target)) {
                return i;
            }
        }
        return -1;
    }

    private boolean acceptPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        Button acceptBtn = null;
        Button fallbackNonDecline = null;
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().trim().toLowerCase(Locale.ROOT);
                boolean isDecline = label.contains("いいえ")
                        || label.contains("拒否")
                        || label.equals("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")
                        || label.contains("disconnect")
                        || label.contains("切断");
                if (isDecline) {
                    continue;
                }
                if (fallbackNonDecline == null) {
                    fallbackNonDecline = button;
                }
                if (label.contains("はい")
                        || label.contains("yes")
                        || label.contains("proceed")
                        || label.contains("accept")
                        || label.contains("承諾")
                        || label.contains("同意")) {
                    acceptBtn = button;
                    break;
                }
            }
        }
        Button chosen = acceptBtn != null ? acceptBtn : fallbackNonDecline;
        if (chosen != null) {
            double cx = chosen.getX() + chosen.getWidth() * 0.5;
            double cy = chosen.getY() + chosen.getHeight() * 0.5;
            LOG.info("Accepting PackConfirmScreen resource pack via button: {}", chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            packAccepted = true;
            tickWait = Math.max(tickWait, 65);
            return true;
        }
        return false;
    }

    private static void moveMouseToGuiPos(Minecraft client, Screen screen, double guiX, double guiY) {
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

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) return;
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) return;
        finished = true;
        disconnectingForVerification = false;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot lounge-lifegame-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        bestEffortCleanupOnFailure(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 8;
    }

    private void bestEffortCleanupOnFailure(Minecraft client) {
        writeHostStopFlagSafe(client);
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            LifeGameSnapshot cur = LifeGameClientState.get().current();
            if (cur != null && cur.open() && !cur.installId().isEmpty()) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.forfeitMatch(
                        cur.installId(), cur.matchGeneration(), cur.stateVersion(),
                        cur.turnSeq(), cur.statusBannerSeq()));
            }
            sendCommand(client, "lounge lifegame forfeit");
            if (tablePlaced || (tableInstallId != null && !tableInstallId.isEmpty()) || tableReadyFlagWritten) {
                sendCommand(client, "execute in minecraft:overworld run tp " + user + " 10001.2 150.0 10002.5");
                sendCommand(client, "lounge remove near");
                sendCommand(client, "setblock 10000 150 10005 minecraft:air");
                sendCommand(client, "setblock 10000 151 10005 minecraft:air");
                sendCommand(client, "setblock 10001 150 10005 minecraft:air");
            }
            sendCommand(client, "clear " + user);
        } catch (Throwable ignored) {
        }
    }

    private void writeHostStopFlag(Minecraft client) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("host-stop.flag"),
                "user=" + user + "\nstoppedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
    }

    private void writeHostStopFlagSafe(Minecraft client) {
        try {
            writeHostStopFlag(client);
        } catch (Throwable ignored) {
        }
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) return;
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
                        screenshots.add(new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) return Path.of(outDirRaw);
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.LoungeLifeGameUiBotScenario\",\n");
        sb.append("  \"fallbackToDefault\": false,\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"passed\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"peerJoined\": ").append(peerJoined).append(",\n");
        sb.append("  \"peerUser\": \"").append(PEER_USER).append("\",\n");
        sb.append("  \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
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
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private static boolean hasActiveOverlay(Minecraft client) {
        if (client == null) {
            return false;
        }
        try {
            if (client.gui != null && client.gui.overlay() != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            for (String name : new String[] {"getOverlay", "overlay"}) {
                try {
                    Method m = client.getClass().getMethod(name);
                    if (m.invoke(client) != null) {
                        return true;
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }
            Object gui = client.gui;
            if (gui != null) {
                for (String name : new String[] {"overlay", "getOverlay"}) {
                    try {
                        Method m = gui.getClass().getMethod(name);
                        if (m.invoke(gui) != null) {
                            return true;
                        }
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                for (String fieldName : new String[] {"overlay"}) {
                    try {
                        Field f = gui.getClass().getDeclaredField(fieldName);
                        f.setAccessible(true);
                        if (f.get(gui) != null) {
                            return true;
                        }
                    } catch (NoSuchFieldException ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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

    private static String escapeJson(String s) {
        if (s == null) return "";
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
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
