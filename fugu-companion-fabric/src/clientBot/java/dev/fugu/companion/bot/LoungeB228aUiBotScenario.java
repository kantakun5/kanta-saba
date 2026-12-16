package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.lounge.LoungeAction;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.LoungeSnapshot.TableView;
import dev.fugu.companion.client.lounge.RouletteAction;
import dev.fugu.companion.client.lounge.RouletteClientState;
import dev.fugu.companion.client.lounge.RouletteSnapshot;
import dev.fugu.companion.fabric.client.lounge.FuguCardTableScreen;
import dev.fugu.companion.fabric.client.lounge.FuguLoungeScreen;
import dev.fugu.companion.fabric.client.lounge.FuguRouletteScreen;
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
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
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
 * B-228a §5-5 real-client evidence scenario for the three Companion lounge screens:
 * launcher open, confirmed poker seat across a forced screen switch ({@code removed()}),
 * poker {@code HAND_OVER} personal cash-out UI, roulette ESC close/reopen with stale-generation
 * CLOSE rejection, death-screen and dimension-switch cleanup, and DISCONNECT state clearing.
 * Every step is recorded in {@code report.json} together with OpenGL screenshots.
 */
public final class LoungeB228aUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 420_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final int EXPECTED_SCREENSHOTS = 7;

    private static final BlockPos ROULETTE_SUPPORT_POS = new BlockPos(10003, 149, 10000);
    private static final BlockPos POKER_SUPPORT_POS = new BlockPos(10003, 149, 10005);

    private enum Phase {
        JOIN_AND_PREPARE,
        BUY_POKER_SEND,
        BUY_POKER_WAIT,
        BUY_ROULETTE_SEND,
        BUY_ROULETTE_WAIT,
        PLACE_POKER,
        PLACE_POKER_WAIT,
        PLACE_ROULETTE,
        PLACE_ROULETTE_WAIT,
        POKER_LAUNCHER_SEND,
        POKER_LAUNCHER_WAIT,
        POKER_LAUNCHER_SHOT,
        POKER_LOBBY_WAIT,
        POKER_LOBBY_LEAVE_WAIT,
        POKER_BOTS_WAIT,
        POKER_TABLE_WAIT,
        POKER_TABLE_SHOT,
        FORCED_SWITCH,
        FORCED_SWITCH_WAIT,
        REOPEN_POKER_SEND,
        REOPEN_POKER_WAIT,
        REOPEN_POKER_SHOT,
        HANDOVER_WAIT,
        HANDOVER_SHOT,
        HANDOVER_LEAVE_WAIT,
        ROULETTE_OPEN_SEND,
        ROULETTE_OPEN_WAIT,
        ROULETTE_PRACTICE_SEND,
        ROULETTE_PRACTICE_WAIT,
        ROULETTE_BET_SEND,
        ROULETTE_BET_WAIT,
        ROULETTE_SHOT,
        ROULETTE_CLOSE_ONCE,
        ROULETTE_CLOSE_VERIFY,
        ROULETTE_REOPEN_SEND,
        ROULETTE_REOPEN_WAIT,
        ROULETTE_STALE_CLOSE_SEND,
        ROULETTE_STALE_CLOSE_VERIFY,
        ROULETTE_STALE_SHOT,
        ROULETTE_LEAVE_WAIT,
        DEATH_OPEN_SEND,
        DEATH_OPEN_WAIT,
        DEATH_KILL_SEND,
        DEATH_WAIT,
        RESPAWN_SEND,
        RESPAWN_WAIT,
        DIMENSION_PREP,
        DIMENSION_OPEN_WAIT,
        DIMENSION_SWITCH_SEND,
        DIMENSION_SWITCH_WAIT,
        DIMENSION_RETURN_SEND,
        DIMENSION_RETURN_WAIT,
        CLEANUP_POKER,
        CLEANUP_ROULETTE,
        CLEANUP_INVENTORY,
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
    private boolean lifeModeSent;
    private boolean arenaConfirmed;
    private boolean pokerPlaced;
    private boolean roulettePlaced;
    private String pokerInstallId = "";
    private String rouletteInstallId = "";
    private long rouletteOldSeq;
    private long rouletteBetBeforeStaleClose;
    private long lastFoldTick = -100;
    private boolean killResent;
    private boolean disconnectingForVerification;
    private boolean disconnectCheckPending;
    private boolean finished;
    private int failFlushTicks = -1;
    private int overlayCooldownTicks = 0;
    private int dimensionReturnSettleTicks = 0;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LoungeB228aUiBotScenario(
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
            // Post-disconnect verification ticks: player/level are gone, so skip world checks
            // and only watch for the DISCONNECT cleanup to land.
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
            if (!"lounge-b228a-ui".equals(scenario)) {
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
            case BUY_POKER_SEND -> {
                // B-238: /lounge buy is a paid 2-step purchase; bots use the admin give path.
                sendCommand(client, "lounge admin give poker");
                subTicks = 0;
                phase = Phase.BUY_POKER_WAIT;
            }
            case BUY_POKER_WAIT -> tickBuyPokerWait(client, now);
            case BUY_ROULETTE_SEND -> {
                sendCommand(client, "lounge admin give roulette");
                subTicks = 0;
                phase = Phase.BUY_ROULETTE_WAIT;
            }
            case BUY_ROULETTE_WAIT -> tickBuyRouletteWait(client, now);
            case PLACE_POKER -> tickPlacePoker(client);
            case PLACE_POKER_WAIT -> tickPlacePokerWait(client, now);
            case PLACE_ROULETTE -> tickPlaceRoulette(client);
            case PLACE_ROULETTE_WAIT -> tickPlaceRouletteWait(client, now);
            case POKER_LAUNCHER_SEND -> {
                closeCurrentScreen(client);
                sendCommand(client, "tp " + user + " 10001.5 150 10005.5 facing 10003.0 150.8 10005.5");
                sendCommand(client, "lounge menu");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.POKER_LAUNCHER_WAIT;
            }
            case POKER_LAUNCHER_WAIT -> tickPokerLauncherWait(client);
            case POKER_LAUNCHER_SHOT -> tickPokerLauncherShot(client, now);
            case POKER_LOBBY_WAIT -> tickPokerLobbyWait(client);
            case POKER_LOBBY_LEAVE_WAIT -> tickPokerLobbyLeaveWait(client, now);
            case POKER_BOTS_WAIT -> tickPokerBotsWait(client);
            case POKER_TABLE_WAIT -> tickPokerTableWait(client);
            case POKER_TABLE_SHOT -> tickPokerTableShot(client, now);
            case FORCED_SWITCH -> tickForcedSwitch(client);
            case FORCED_SWITCH_WAIT -> tickForcedSwitchWait(client, now);
            case REOPEN_POKER_SEND -> {
                sendCommand(client, "tp " + user + " 10001.5 150 10005.5 facing 10003.0 150.8 10005.5");
                sendCommand(client, "lounge menu");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.REOPEN_POKER_WAIT;
            }
            case REOPEN_POKER_WAIT -> tickReopenPokerWait(client);
            case REOPEN_POKER_SHOT -> tickReopenPokerShot(client, now);
            case HANDOVER_WAIT -> tickHandoverWait(client);
            case HANDOVER_SHOT -> tickHandoverShot(client, now);
            case HANDOVER_LEAVE_WAIT -> tickHandoverLeaveWait(client, now);
            case ROULETTE_OPEN_SEND -> {
                closeCurrentScreen(client);
                sendCommand(client, "tp " + user + " 10001.5 150 10000.5 facing 10003.5 150.8 10000.5");
                sendCommand(client, "lounge roulette");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.ROULETTE_OPEN_WAIT;
            }
            case ROULETTE_OPEN_WAIT -> tickRouletteOpenWait(client);
            case ROULETTE_PRACTICE_SEND -> {
                if (!LoungeNetworking.sendRouletteAction(
                        RouletteAction.setMode(rouletteInstallId, true))) {
                    throw new IllegalStateException("Failed to send RouletteAction.setMode(practice=true)");
                }
                subTicks = 0;
                phase = Phase.ROULETTE_PRACTICE_WAIT;
            }
            case ROULETTE_PRACTICE_WAIT -> tickRoulettePracticeWait(client);
            case ROULETTE_BET_SEND -> {
                if (!LoungeNetworking.sendRouletteAction(
                        RouletteAction.placeBet(rouletteInstallId, "S_17", 500L))) {
                    throw new IllegalStateException("Failed to send RouletteAction.placeBet(S_17,500)");
                }
                subTicks = 0;
                phase = Phase.ROULETTE_BET_WAIT;
            }
            case ROULETTE_BET_WAIT -> tickRouletteBetWait(client, 500L, Phase.ROULETTE_SHOT);
            case ROULETTE_SHOT -> tickRouletteShot(client, now);
            case ROULETTE_CLOSE_ONCE -> tickRouletteCloseOnce(client);
            case ROULETTE_CLOSE_VERIFY -> tickRouletteCloseVerify(client, now);
            case ROULETTE_REOPEN_SEND -> {
                sendCommand(client, "tp " + user + " 10001.5 150 10000.5 facing 10003.5 150.8 10000.5");
                sendCommand(client, "lounge roulette");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.ROULETTE_REOPEN_WAIT;
            }
            case ROULETTE_REOPEN_WAIT -> tickRouletteReopenWait(client);
            case ROULETTE_STALE_CLOSE_SEND -> tickRouletteStaleCloseSend(client);
            case ROULETTE_STALE_CLOSE_VERIFY -> tickRouletteStaleCloseVerify(client);
            case ROULETTE_STALE_SHOT -> tickRouletteStaleShot(client, now);
            case ROULETTE_LEAVE_WAIT -> tickRouletteLeaveWait(client, now);
            case DEATH_OPEN_SEND -> {
                closeCurrentScreen(client);
                sendCommand(client, "tp " + user + " 10001.5 150 10005.5 facing 10003.0 150.8 10005.5");
                sendCommand(client, "lounge menu");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.DEATH_OPEN_WAIT;
            }
            case DEATH_OPEN_WAIT -> tickDeathOpenWait(client);
            case DEATH_KILL_SEND -> {
                sendCommand(client, "kill " + user);
                killResent = false;
                subTicks = 0;
                phase = Phase.DEATH_WAIT;
            }
            case DEATH_WAIT -> tickDeathWait(client);
            case RESPAWN_SEND -> tickRespawnSend(client);
            case RESPAWN_WAIT -> tickRespawnWait(client, now);
            case DIMENSION_PREP -> tickDimensionPrep(client);
            case DIMENSION_OPEN_WAIT -> tickDimensionOpenWait(client);
            case DIMENSION_SWITCH_SEND -> {
                sendCommand(client, "gamemode creative");
                sendCommand(client, "execute in minecraft:the_nether run tp " + user + " 0 80 0");
                subTicks = 0;
                phase = Phase.DIMENSION_SWITCH_WAIT;
            }
            case DIMENSION_SWITCH_WAIT -> tickDimensionSwitchWait(client, now);
            case DIMENSION_RETURN_SEND -> {
                sendCommand(
                        client,
                        "execute in minecraft:overworld run tp "
                                + user
                                + " 10000.5 150 10000.5 facing 10003.0 150.8 10002.5");
                subTicks = 0;
                dimensionReturnSettleTicks = 0;
                phase = Phase.DIMENSION_RETURN_WAIT;
            }
            case DIMENSION_RETURN_WAIT -> tickDimensionReturnWait(client, now);
            case CLEANUP_POKER -> tickCleanupPoker(client);
            case CLEANUP_ROULETTE -> tickCleanupRoulette(client);
            case CLEANUP_INVENTORY -> {
                closeCurrentScreen(client);
                sendCommand(client, "clear " + user);
                tickWait = 6;
                phase = Phase.DISCONNECT_SEND;
            }
            case DISCONNECT_SEND -> tickDisconnectSend(client);
            case DISCONNECT_VERIFY -> {}
            case DONE -> {}
        }
    }

    // ---- Arena / purchase / placement (patterns from LoungeCardsUiBotScenario) ----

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
        // Seed balance and treasury solvency for purchases and practice/real roulette.
        sendCommand(client, "fugujobs grant " + user + " 700000");
        subTicks = 0;
        tickWait = 20;
        phase = Phase.BUY_POKER_SEND;
    }

    private void tickBuyPokerWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.CRIMSON_SLAB);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 300) {
                throw new IllegalStateException("Poker Table item (crimson_slab) not received after /lounge admin give poker");
            }
            return;
        }
        recordPass("buy_poker_table", "slot=" + slot, now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.BUY_ROULETTE_SEND;
    }

    private void tickBuyRouletteWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.MANGROVE_SLAB);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 300) {
                throw new IllegalStateException(
                        "Roulette Table item (mangrove_slab) not received after /lounge admin give roulette");
            }
            return;
        }
        recordPass("buy_roulette_table", "slot=" + slot, now);
        sendCommand(client, "tp " + user + " 10000.5 150 10005.5 facing 10003.5 149.5 10005.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.PLACE_POKER;
    }

    private void tickPlacePoker(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for poker placement");
        }
        int slot = findHotbarSlot(player, Items.CRIMSON_SLAB);
        if (slot < 0) {
            throw new IllegalStateException("Poker Table item missing before placement");
        }
        player.getInventory().setSelectedSlot(slot);
        clearClientChat(client);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10003.5, 150.0, 10005.5),
                        Direction.UP,
                        POKER_SUPPORT_POS,
                        false));
        subTicks = 0;
        phase = Phase.PLACE_POKER_WAIT;
    }

    private void tickPlacePokerWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.CRIMSON_SLAB);
        if (slot >= 0) {
            subTicks++;
            if (subTicks == 40 && client.gameMode != null) {
                player.getInventory().setSelectedSlot(slot);
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(
                                new Vec3(10003.5, 150.0, 10005.5),
                                Direction.UP,
                                POKER_SUPPORT_POS,
                                false));
            }
            if (subTicks > 300) {
                throw new IllegalStateException("Poker Table item was not consumed on placement");
            }
            return;
        }
        pokerPlaced = true;
        recordPass("place_poker_table", "placed at 10003,150,10005", now);
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 facing 10003.5 149.5 10000.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.PLACE_ROULETTE;
    }

    private void tickPlaceRoulette(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for roulette placement");
        }
        int slot = findHotbarSlot(player, Items.MANGROVE_SLAB);
        if (slot < 0) {
            throw new IllegalStateException("Roulette Table item missing before placement");
        }
        player.getInventory().setSelectedSlot(slot);
        clearClientChat(client);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10003.5, 150.0, 10000.5),
                        Direction.UP,
                        ROULETTE_SUPPORT_POS,
                        false));
        subTicks = 0;
        phase = Phase.PLACE_ROULETTE_WAIT;
    }

    private void tickPlaceRouletteWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.MANGROVE_SLAB);
        if (slot >= 0) {
            subTicks++;
            if (subTicks == 40 && client.gameMode != null) {
                player.getInventory().setSelectedSlot(slot);
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(
                                new Vec3(10003.5, 150.0, 10000.5),
                                Direction.UP,
                                ROULETTE_SUPPORT_POS,
                                false));
            }
            if (subTicks > 300) {
                throw new IllegalStateException("Roulette Table item was not consumed on placement");
            }
            return;
        }
        roulettePlaced = true;
        recordPass("place_roulette_table", "placed at 10003,150,10000", now);
        player.getInventory().setSelectedSlot(8);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.POKER_LAUNCHER_SEND;
    }

    // ---- Poker: launcher (Shot 1), active table (Shot 2), forced switch (Shot 3) ----

    private void tickPokerLauncherWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguLoungeScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            if (snap.open()
                    && snap.hasLauncher()
                    && "POKER_TABLE".equalsIgnoreCase(snap.furnitureType())
                    && "PLAY".equalsIgnoreCase(snap.activeTab())) {
                pokerInstallId = snap.installId();
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 5;
                phase = Phase.POKER_LAUNCHER_SHOT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 80) {
            sendCommand(client, "lounge menu");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("FuguLoungeScreen PLAY tab did not open for POKER_TABLE");
        }
    }

    private void tickPokerLauncherShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguLoungeScreen screen = requireLoungeScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-lounge-launcher-screen.png");
        recordPass("poker_launcher_shot", "installId=" + pokerInstallId, now);
        // §5-5 unconfirmed-lobby check: with fillWithBots still false, create the lobby,
        // confirm participation, then explicitly leave it before starting the confirmed match.
        if (!LoungeNetworking.sendAction(LoungeAction.startOrOpen(pokerInstallId))) {
            throw new IllegalStateException("Failed to create unconfirmed poker lobby");
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.POKER_LOBBY_WAIT;
    }

    private void tickPokerLobbyWait(Minecraft client) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        LoungeSnapshot snap = screen.currentSnapshot();
        if (snap.hasLauncher()) {
            var launcher = snap.launcher();
            if ("WAITING".equalsIgnoreCase(launcher.lobbyState())
                    && launcher.viewerInMatch()
                    && !launcher.fillWithBots()) {
                if (!LoungeNetworking.sendAction(LoungeAction.leaveMatch(pokerInstallId))) {
                    throw new IllegalStateException("Failed to send leaveMatch for unconfirmed lobby");
                }
                subTicks = 0;
                tickWait = 3;
                phase = Phase.POKER_LOBBY_LEAVE_WAIT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 60) {
            LoungeNetworking.sendAction(LoungeAction.startOrOpen(pokerInstallId));
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Unconfirmed poker lobby was not created: lobbyState="
                            + (snap.hasLauncher() ? snap.launcher().lobbyState() : "no-launcher")
                            + ", viewerInMatch="
                            + (snap.hasLauncher() && snap.launcher().viewerInMatch()));
        }
    }

    private void tickPokerLobbyLeaveWait(Minecraft client, long now) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        LoungeSnapshot snap = screen.currentSnapshot();
        if (snap.hasLauncher()) {
            var launcher = snap.launcher();
            if (!launcher.viewerInMatch() && !"WAITING".equalsIgnoreCase(launcher.lobbyState())) {
                recordPass(
                        "poker_unconfirmed_lobby_leave",
                        "lobbyState=" + launcher.lobbyState()
                                + ",viewerInMatch=" + launcher.viewerInMatch()
                                + ",fillWithBots=" + launcher.fillWithBots(),
                        now);
                if (!LoungeNetworking.sendAction(LoungeAction.toggleBots(pokerInstallId, true, 3))) {
                    throw new IllegalStateException("Failed to enable AI bots on poker table");
                }
                subTicks = 0;
                tickWait = 3;
                phase = Phase.POKER_BOTS_WAIT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 60) {
            LoungeNetworking.sendAction(LoungeAction.leaveMatch(pokerInstallId));
        }
        if (subTicks > 300) {
            throw new IllegalStateException("Unconfirmed poker lobby seat was not released");
        }
    }

    private void tickPokerBotsWait(Minecraft client) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        LoungeSnapshot snap = screen.currentSnapshot();
        if (snap.hasLauncher() && snap.launcher().fillWithBots()) {
            if (!LoungeNetworking.sendAction(LoungeAction.startOrOpen(pokerInstallId))) {
                throw new IllegalStateException("Failed to start Poker vs AI bots");
            }
            subTicks = 0;
            phase = Phase.POKER_TABLE_WAIT;
            return;
        }
        subTicks++;
        if (subTicks == 30) {
            LoungeNetworking.sendAction(LoungeAction.toggleBots(pokerInstallId, true, 3));
        }
        if (subTicks > 200) {
            throw new IllegalStateException("Poker table launcher did not confirm AI bots ON");
        }
    }

    private void tickPokerTableWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguCardTableScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            TableView tv = snap.table();
            if (snap.open()
                    && tv != null
                    && isPokerGameType(tv.gameType())
                    && tv.viewerSeatIndex() >= 0
                    && tv.viewerHand().size() == 2) {
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 15;
                phase = Phase.POKER_TABLE_SHOT;
                return;
            }
        }
        subTicks++;
        if (subTicks > 350) {
            throw new IllegalStateException("FuguCardTableScreen did not open for Poker");
        }
    }

    private void tickPokerTableShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguCardTableScreen screen = requireCardTableScreen(client);
        TableView tv = screen.currentSnapshot().table();
        if (tv == null || !isPokerGameType(tv.gameType()) || tv.viewerSeatIndex() < 0) {
            throw new IllegalStateException("Expected seated POKER TableView before screenshot");
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-poker-active-table.png");
        recordPass(
                "poker_active_table_shot",
                "installId=" + pokerInstallId + ",seat=" + tv.viewerSeatIndex()
                        + ",phase=" + tv.phase() + ",hand=" + tv.viewerHand().size(),
                now);
        subTicks = 0;
        phase = Phase.FORCED_SWITCH;
    }

    private void tickForcedSwitch(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        // Force a different screen over the confirmed-match table: FuguCardTableScreen.removed()
        // fires and must end only the UI subscription, never the seat.
        client.gui.setScreen(new InventoryScreen(player));
        subTicks = 0;
        tickWait = 20;
        phase = Phase.FORCED_SWITCH_WAIT;
    }

    private void tickForcedSwitchWait(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof InventoryScreen)) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("InventoryScreen was not shown by forced switch");
            }
            return;
        }
        LoungeSnapshot state = LoungeClientState.get().current();
        TableView tv = state == null ? null : state.table();
        boolean seatKept = state != null
                && state.open()
                && pokerInstallId.equals(state.installId())
                && tv != null
                && tv.viewerSeatIndex() >= 0;
        if (!seatKept) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "Poker seat was not kept after forced screen switch: open="
                                + (state != null && state.open())
                                + ", installId=" + (state == null ? "null" : state.installId())
                                + ", table=" + tv);
            }
            return;
        }
        recordPass(
                "poker_seat_survives_forced_switch",
                "installId=" + pokerInstallId + ",seat=" + tv.viewerSeatIndex()
                        + ",phase=" + tv.phase(),
                now);
        client.gui.setScreen(null);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.REOPEN_POKER_SEND;
    }

    private void tickReopenPokerWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguCardTableScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            TableView tv = snap.table();
            if (snap.open()
                    && tv != null
                    && isPokerGameType(tv.gameType())
                    && pokerInstallId.equals(snap.installId())
                    && tv.viewerSeatIndex() >= 0) {
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 10;
                phase = Phase.REOPEN_POKER_SHOT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 80) {
            sendCommand(client, "lounge menu");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("FuguCardTableScreen did not reopen the same poker match");
        }
    }

    private void tickReopenPokerShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguCardTableScreen screen = requireCardTableScreen(client);
        TableView tv = screen.currentSnapshot().table();
        if (tv == null || tv.viewerSeatIndex() < 0) {
            throw new IllegalStateException("Reopened poker screen lost the confirmed seat");
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-poker-reopen-after-screen-switch.png");
        recordPass(
                "poker_reopen_after_screen_switch_shot",
                "installId=" + pokerInstallId + ",seat=" + tv.viewerSeatIndex()
                        + ",phase=" + tv.phase(),
                now);
        subTicks = 0;
        lastFoldTick = -100;
        phase = Phase.HANDOVER_WAIT;
    }

    // ---- Poker HAND_OVER cash-out (Shot 4) ----

    private void tickHandoverWait(Minecraft client) {
        FuguCardTableScreen screen = requireCardTableScreen(client);
        TableView tv = screen.currentSnapshot().table();
        if (tv == null) {
            throw new IllegalStateException("Poker TableView vanished while waiting for HAND_OVER");
        }
        if ("HAND_OVER".equalsIgnoreCase(tv.phase())) {
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            subTicks = 0;
            tickWait = 2;
            phase = Phase.HANDOVER_SHOT;
            return;
        }
        if ("FINISHED".equalsIgnoreCase(tv.phase())) {
            throw new IllegalStateException("Poker match finished before HAND_OVER cash-out window");
        }
        // Drive the hand to completion: fold whenever it is our turn (retry next hand if the
        // 100-tick HAND_OVER window passed unobserved).
        if (tv.canFold() && subTicks - lastFoldTick >= 15) {
            lastFoldTick = subTicks;
            LoungeNetworking.sendAction(LoungeAction.pokerFold(pokerInstallId));
        }
        subTicks++;
        if (subTicks > 2400) {
            throw new IllegalStateException(
                    "Timed out waiting for poker HAND_OVER, phase=" + tv.phase());
        }
    }

    private void tickHandoverShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguCardTableScreen screen = requireCardTableScreen(client);
        TableView tv = screen.currentSnapshot().table();
        if (tv == null || !"HAND_OVER".equalsIgnoreCase(tv.phase())) {
            throw new IllegalStateException(
                    "HAND_OVER window closed before screenshot, phase=" + (tv == null ? "null" : tv.phase()));
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-poker-hand-over-cashout-ui.png");
        recordPass(
                "poker_hand_over_cashout_ui_shot",
                "phase=HAND_OVER,seat=" + tv.viewerSeatIndex() + ",canNextHand=" + tv.canNextHand(),
                now);
        if (!LoungeNetworking.sendAction(LoungeAction.pokerLeave(pokerInstallId))) {
            throw new IllegalStateException("Failed to send ACT_POKER_LEAVE (personal cash-out)");
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.HANDOVER_LEAVE_WAIT;
    }

    private void tickHandoverLeaveWait(Minecraft client, long now) {
        LoungeSnapshot state = LoungeClientState.get().current();
        boolean leftTable = state == null || !state.open() || state.table() == null
                || state.table().viewerSeatIndex() < 0
                || !(client.gui.screen() instanceof FuguCardTableScreen);
        if (leftTable) {
            recordPass("poker_cashout_leave", "personal cash-out completed", now);
            closeCurrentScreen(client);
            subTicks = 0;
            tickWait = 8;
            phase = Phase.ROULETTE_OPEN_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 60) {
            LoungeNetworking.sendAction(LoungeAction.pokerLeave(pokerInstallId));
        }
        if (subTicks > 300) {
            throw new IllegalStateException("Personal cash-out did not leave the poker seat");
        }
    }

    // ---- Roulette: practice bet (Shot 5), ESC close/reopen + stale CLOSE (Shot 6) ----

    private void openRouletteFromLauncherIfNeeded(Minecraft client) {
        if (client.gui.screen() instanceof FuguLoungeScreen loungeScreen) {
            LoungeSnapshot snap = loungeScreen.currentSnapshot();
            if (snap.open()
                    && !snap.installId().isEmpty()
                    && "ROULETTE_TABLE".equalsIgnoreCase(snap.furnitureType())) {
                rouletteInstallId = snap.installId();
                LoungeNetworking.sendAction(LoungeAction.startOrOpen(rouletteInstallId));
            }
        }
    }

    private boolean rouletteScreenReady(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguRouletteScreen screen)) {
            return false;
        }
        RouletteSnapshot snap = screen.currentSnapshot();
        if (!snap.open() || snap.installId().isEmpty()) {
            return false;
        }
        rouletteInstallId = snap.installId();
        return true;
    }

    private void tickRouletteOpenWait(Minecraft client) {
        if (rouletteScreenReady(client)) {
            subTicks = 0;
            tickWait = 5;
            phase = Phase.ROULETTE_PRACTICE_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 1 || subTicks % 40 == 0) {
            openRouletteFromLauncherIfNeeded(client);
        }
        if (subTicks == 120) {
            sendCommand(client, "lounge roulette");
        }
        if (subTicks > 350) {
            throw new IllegalStateException("FuguRouletteScreen did not open");
        }
    }

    private void tickRoulettePracticeWait(Minecraft client) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        if (screen.currentSnapshot().practiceMode()) {
            subTicks = 0;
            tickWait = 3;
            phase = Phase.ROULETTE_BET_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 60) {
            LoungeNetworking.sendRouletteAction(RouletteAction.setMode(rouletteInstallId, true));
        }
        if (subTicks > 250) {
            throw new IllegalStateException("Timed out waiting for roulette practice mode");
        }
    }

    private void tickRouletteBetWait(Minecraft client, long expectedTotal, Phase nextPhase) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        RouletteSnapshot snap = screen.currentSnapshot();
        if (snap.viewerTotalBetUnits() == expectedTotal) {
            subTicks = 0;
            tickWait = 3;
            phase = nextPhase;
            return;
        }
        subTicks++;
        if (subTicks == 60 && snap.viewerTotalBetUnits() == 0L) {
            LoungeNetworking.sendRouletteAction(RouletteAction.placeBet(rouletteInstallId, "S_17", 500L));
        }
        if (subTicks > 250) {
            throw new IllegalStateException(
                    "Timed out waiting for roulette bets total=" + expectedTotal
                            + " actual=" + snap.viewerTotalBetUnits()
                            + " banner=" + snap.statusBanner());
        }
    }

    private void tickRouletteShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        FuguRouletteScreen screen = requireRouletteScreen(client);
        RouletteSnapshot snap = screen.currentSnapshot();
        if (!snap.practiceMode() || snap.viewerTotalBetUnits() != 500L) {
            throw new IllegalStateException(
                    "Expected practice bet of 500 before screenshot, total=" + snap.viewerTotalBetUnits());
        }
        rouletteOldSeq = snap.statusBannerSeq();
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-roulette-table-screen.png");
        recordPass(
                "roulette_practice_bet_shot",
                "practice=true,total=" + snap.viewerTotalBetUnits() + ",seq=" + rouletteOldSeq,
                now);
        subTicks = 0;
        phase = Phase.ROULETTE_CLOSE_ONCE;
    }

    private void tickRouletteCloseOnce(Minecraft client) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        // onClose() internally also triggers removed() via setScreen(parent); the shared
        // LoungeScreenCloseGuard must emit CLOSE exactly once for this instance.
        screen.onClose();
        subTicks = 0;
        tickWait = 15;
        phase = Phase.ROULETTE_CLOSE_VERIFY;
    }

    private void tickRouletteCloseVerify(Minecraft client, long now) {
        if (client.gui.screen() instanceof FuguRouletteScreen) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("FuguRouletteScreen did not close on onClose()");
            }
            return;
        }
        RouletteSnapshot state = RouletteClientState.get().current();
        boolean betKept = state != null
                && state.open()
                && rouletteInstallId.equals(state.installId())
                && state.viewerTotalBetUnits() == 500L;
        if (!betKept) {
            throw new IllegalStateException(
                    "Roulette seat/bet lost after screen close: open="
                            + (state != null && state.open())
                            + ", total=" + (state == null ? "null" : state.viewerTotalBetUnits()));
        }
        recordPass(
                "roulette_close_once_seat_kept",
                "oldSeq=" + rouletteOldSeq + ",totalAfterClose=" + state.viewerTotalBetUnits(),
                now);
        subTicks = 0;
        phase = Phase.ROULETTE_REOPEN_SEND;
    }

    private void tickRouletteReopenWait(Minecraft client) {
        if (rouletteScreenReady(client)) {
            FuguRouletteScreen screen = requireRouletteScreen(client);
            RouletteSnapshot snap = screen.currentSnapshot();
            if (snap.statusBannerSeq() > rouletteOldSeq
                    && snap.viewerTotalBetUnits() == 500L) {
                subTicks = 0;
                tickWait = 5;
                phase = Phase.ROULETTE_STALE_CLOSE_SEND;
                return;
            }
        }
        subTicks++;
        if (subTicks == 1 || subTicks % 40 == 0) {
            openRouletteFromLauncherIfNeeded(client);
        }
        if (subTicks == 120) {
            sendCommand(client, "lounge roulette");
        }
        if (subTicks > 350) {
            throw new IllegalStateException(
                    "FuguRouletteScreen did not reopen with a newer seq and the kept bet");
        }
    }

    private void tickRouletteStaleCloseSend(Minecraft client) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        RouletteSnapshot snap = screen.currentSnapshot();
        rouletteBetBeforeStaleClose = snap.viewerTotalBetUnits();
        if (!LoungeNetworking.sendRouletteAction(
                RouletteAction.close(rouletteInstallId, rouletteOldSeq))) {
            throw new IllegalStateException("Failed to send stale-generation RouletteAction.close");
        }
        subTicks = 0;
        tickWait = 15;
        phase = Phase.ROULETTE_STALE_CLOSE_VERIFY;
    }

    private void tickRouletteStaleCloseVerify(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguRouletteScreen screen)) {
            throw new IllegalStateException("Current roulette screen was closed by a stale CLOSE");
        }
        RouletteSnapshot snap = screen.currentSnapshot();
        if (!snap.open() || snap.viewerTotalBetUnits() != rouletteBetBeforeStaleClose) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "Roulette bet changed after stale CLOSE: total=" + snap.viewerTotalBetUnits());
            }
            return;
        }
        // Subscription must still be alive: a fresh bet updates the snapshot total.
        if (!LoungeNetworking.sendRouletteAction(
                RouletteAction.placeBet(rouletteInstallId, "RED", 500L))) {
            throw new IllegalStateException("Failed to send probe bet after stale CLOSE");
        }
        rouletteBetBeforeStaleClose = snap.viewerTotalBetUnits() + 500L;
        subTicks = 0;
        phase = Phase.ROULETTE_STALE_SHOT;
    }

    private void tickRouletteStaleShot(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        // Entered from STALE_CLOSE_VERIFY after the probe bet was sent; wait for its echo.
        if (!(client.gui.screen() instanceof FuguRouletteScreen screen)) {
            throw new IllegalStateException("Roulette screen closed during stale-close verification");
        }
        RouletteSnapshot snap = screen.currentSnapshot();
        if (!snap.open() || snap.viewerTotalBetUnits() != rouletteBetBeforeStaleClose) {
            subTicks++;
            if (subTicks == 60 && snap.viewerTotalBetUnits() == 500L) {
                LoungeNetworking.sendRouletteAction(
                        RouletteAction.placeBet(rouletteInstallId, "RED", 500L));
            }
            if (subTicks > 250) {
                throw new IllegalStateException(
                        "No updated snapshot after stale CLOSE (subscription dead?): total="
                                + snap.viewerTotalBetUnits() + " banner=" + snap.statusBanner());
            }
            return;
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-roulette-after-esc-reopen-and-stale-close.png");
        recordPass(
                "roulette_stale_close_rejected",
                "oldSeq=" + rouletteOldSeq + ",newSeq=" + snap.statusBannerSeq()
                        + ",total=" + snap.viewerTotalBetUnits(),
                now);
        if (!LoungeNetworking.sendRouletteAction(RouletteAction.leaveTable(rouletteInstallId))) {
            throw new IllegalStateException("Failed to send RouletteAction.leaveTable");
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.ROULETTE_LEAVE_WAIT;
    }

    private void tickRouletteLeaveWait(Minecraft client, long now) {
        if (!RouletteClientState.get().current().open()
                && !LoungeClientState.get().current().open()
                && client.gui.screen() == null) {
            recordPass("roulette_leave_table", "explicit leave completed", now);
            subTicks = 0;
            tickWait = 8;
            phase = Phase.DEATH_OPEN_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 40) {
            closeCurrentScreen(client);
            sendCommand(client, "lounge roulette leave");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("Timed out waiting to leave roulette table");
        }
    }

    // ---- Death screen (Shot 7a) ----

    private void tickDeathOpenWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguLoungeScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            if (snap.open() && snap.hasLauncher() && "POKER_TABLE".equalsIgnoreCase(snap.furnitureType())) {
                pokerInstallId = snap.installId();
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 5;
                phase = Phase.DEATH_KILL_SEND;
                return;
            }
        }
        subTicks++;
        if (subTicks == 80) {
            sendCommand(client, "lounge menu");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("Launcher did not open before death test");
        }
    }

    private void tickDeathWait(Minecraft client) {
        Screen active = client.gui.screen();
        if (active instanceof DeathScreen) {
            subTicks = 0;
            phase = Phase.RESPAWN_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 100 && !killResent) {
            killResent = true;
            sendCommand(client, "kill " + user);
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "DeathScreen never appeared after kill, actual screen=" + active);
        }
    }

    private void tickRespawnSend(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("LocalPlayer missing before respawn");
            }
            return;
        }
        player.respawn();
        subTicks = 0;
        tickWait = 10;
        phase = Phase.RESPAWN_WAIT;
    }

    private void tickRespawnWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Screen active = client.gui.screen();
        boolean alive = player != null && client.level != null && player.isAlive();
        boolean loungeClosed = !(active instanceof FuguLoungeScreen)
                && !(active instanceof FuguCardTableScreen)
                && !(active instanceof FuguRouletteScreen);
        if (alive && loungeClosed) {
            recordPass("death_respawn_recovery", "screen=" + (active == null ? "null" : active.getClass().getSimpleName()), now);
            sendCommand(client, "tp " + user + " 10000.5 150 10000.5");
            subTicks = 0;
            tickWait = 15;
            phase = Phase.DIMENSION_PREP;
            return;
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Did not recover after respawn: alive=" + alive + ", screen=" + active);
        }
    }

    // ---- Dimension switch (Shot 7b) ----

    private void tickDimensionPrep(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        double dx = Math.abs(player.getX() - ARENA_X);
        double dz = Math.abs(player.getZ() - ARENA_Z);
        if (dx > 20.0 || dz > 20.0) {
            subTicks++;
            if (subTicks == 60) {
                sendCommand(client, "tp " + user + " 10000.5 150 10000.5");
            }
            if (subTicks > 300) {
                throw new IllegalStateException("Did not return near the arena after respawn");
            }
            return;
        }
        sendCommand(client, "tp " + user + " 10001.5 150 10000.5 facing 10003.5 150.8 10000.5");
        sendCommand(client, "lounge roulette");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.DIMENSION_OPEN_WAIT;
    }

    private void tickDimensionOpenWait(Minecraft client) {
        if (rouletteScreenReady(client)) {
            subTicks = 0;
            tickWait = 5;
            phase = Phase.DIMENSION_SWITCH_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 1 || subTicks % 40 == 0) {
            openRouletteFromLauncherIfNeeded(client);
        }
        if (subTicks == 120) {
            sendCommand(client, "lounge roulette");
        }
        if (subTicks > 350) {
            throw new IllegalStateException("Roulette screen did not open before dimension switch");
        }
    }

    private void tickDimensionSwitchWait(Minecraft client, long now) {
        boolean screenCleared = !(client.gui.screen() instanceof FuguRouletteScreen)
                && !(client.gui.screen() instanceof FuguLoungeScreen)
                && !(client.gui.screen() instanceof FuguCardTableScreen);
        boolean rouletteCleared = !RouletteClientState.get().current().open();
        boolean loungeCleared = !LoungeClientState.get().current().open();
        if (screenCleared && rouletteCleared && loungeCleared) {
            recordPass(
                    "dimension_switch_cleared_state",
                    "screenCleared=true,rouletteCleared=true,loungeCleared=true",
                    now);
            subTicks = 0;
            tickWait = 10;
            dimensionReturnSettleTicks = 0;
            phase = Phase.DIMENSION_RETURN_SEND;
            return;
        }
        subTicks++;
        if (subTicks > 400) {
            throw new IllegalStateException(
                    "Lounge state was not cleared after dimension switch: screen="
                            + client.gui.screen() + ", rouletteOpen="
                            + RouletteClientState.get().current().open() + ", loungeOpen="
                            + LoungeClientState.get().current().open());
        }
    }

    private void tickDimensionReturnWait(Minecraft client, long now) {
        if (hasActiveOverlay(client) || overlayCooldownTicks > 0) {
            overlayCooldownTicks = Math.max(overlayCooldownTicks, 25);
            return;
        }
        LocalPlayer player = client.player;
        String dimStr =
                client.level == null
                        ? ""
                        : client.level.dimension().toString().toLowerCase(Locale.ROOT);
        boolean inOverworld = dimStr.contains("overworld") && !dimStr.contains("nether");
        boolean backAtArena = player != null
                && client.level != null
                && inOverworld
                && player.isAlive()
                && Math.abs(player.getX() - ARENA_X) < 20.0
                && Math.abs(player.getZ() - ARENA_Z) < 20.0;
        if (backAtArena) {
            dimensionReturnSettleTicks++;
            if (dimensionReturnSettleTicks >= 35 && !hasActiveOverlay(client)) {
                clearVanillaToasts(client);
                captureScreenshot(client, "07-after-death-and-dimension-switch.png");
                recordPass("dimension_return_arena_shot", "creativeDimensionRoundTrip=PASS", now);
                subTicks = 0;
                tickWait = 8;
                phase = Phase.CLEANUP_POKER;
            }
            return;
        }
        dimensionReturnSettleTicks = 0;
        subTicks++;
        if (subTicks > 400) {
            throw new IllegalStateException("Did not return to the overworld arena after dimension switch");
        }
    }

    // ---- Cleanup and verified disconnect ----

    private void tickCleanupPoker(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "tp " + user + " 10001.5 150 10005.5");
        sendCommand(client, "lounge remove near");
        pokerPlaced = false;
        tickWait = 8;
        phase = Phase.CLEANUP_ROULETTE;
    }

    private void tickCleanupRoulette(Minecraft client) {
        sendCommand(client, "tp " + user + " 10001.5 150 10000.5");
        // Idempotent: ensures any lingering seat (e.g. after the dimension round-trip raced
        // the server's 2s auto-unseat tick) is released before table removal.
        sendCommand(client, "lounge roulette leave");
        sendCommand(client, "lounge remove near");
        roulettePlaced = false;
        tickWait = 8;
        phase = Phase.CLEANUP_INVENTORY;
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
                        .disconnect(Component.literal("clientBot lounge-b228a-ui finished"));
            }
        } catch (Throwable ignored) {
        }
    }

    private void tickDisconnectVerify(Minecraft client) {
        boolean loungeCleared = !LoungeClientState.get().current().open();
        boolean rouletteCleared = !RouletteClientState.get().current().open();
        if (!loungeCleared || !rouletteCleared) {
            if (subTicks > 200) {
                failAndStop(client, new IllegalStateException(
                        "Client states not cleared after DISCONNECT: loungeOpen="
                                + LoungeClientState.get().current().open()
                                + ", rouletteOpen=" + RouletteClientState.get().current().open()));
            }
            return;
        }
        long now = System.currentTimeMillis();
        recordPass("disconnect_state_clear", "loungeCleared=true,rouletteCleared=true", now);
        finished = true;
        phase = Phase.DONE;
        try {
            writeReport("PASS", null, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        shutdownClient(client);
    }

    // ---- Shared helpers (patterns from LoungeCardsUiBotScenario / LoungeRouletteUiBotScenario) ----

    private FuguLoungeScreen requireLoungeScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguLoungeScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguLoungeScreen at phase=" + phase + ", actual=" + client.gui.screen());
    }

    private FuguCardTableScreen requireCardTableScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguCardTableScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguCardTableScreen at phase=" + phase + ", actual=" + client.gui.screen());
    }

    private FuguRouletteScreen requireRouletteScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguRouletteScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguRouletteScreen at phase=" + phase + ", actual=" + client.gui.screen());
    }

    private static LocalPlayer requirePlayer(Minecraft client) {
        if (client.player == null) {
            throw new IllegalStateException("LocalPlayer is null");
        }
        return client.player;
    }

    private static boolean isPokerGameType(String gameType) {
        if (gameType == null) {
            return false;
        }
        String norm = gameType.trim().toUpperCase(Locale.ROOT);
        return "POKER".equals(norm) || "TEXAS_HOLDEM".equals(norm);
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
            double cy = chosen.getHeight() + chosen.getWidth() * 0.5;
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
        LOG.error("clientBot lounge-b228a-ui failed at phase={}: {}", phase, msg, t);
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
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            sendCommand(client, "lounge leave");
            sendCommand(client, "lounge roulette leave");
            if (pokerPlaced || (pokerInstallId != null && !pokerInstallId.isEmpty())) {
                sendCommand(client, "execute in minecraft:overworld run tp " + user + " 10001.5 150 10005.5");
                sendCommand(client, "lounge remove near");
            }
            if (roulettePlaced || (rouletteInstallId != null && !rouletteInstallId.isEmpty())) {
                sendCommand(client, "execute in minecraft:overworld run tp " + user + " 10001.5 150 10000.5");
                sendCommand(client, "lounge remove near");
            }
            sendCommand(client, "clear " + user);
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
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.LoungeB228aUiBotScenario\",\n");
        sb.append("  \"fallbackToDefault\": false,\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"passed\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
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
