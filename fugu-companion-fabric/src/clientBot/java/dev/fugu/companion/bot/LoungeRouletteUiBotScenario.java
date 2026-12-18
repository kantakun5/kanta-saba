package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.lounge.LoungeAction;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.RouletteAction;
import dev.fugu.companion.client.lounge.RouletteClientState;
import dev.fugu.companion.client.lounge.RouletteLayoutMath;
import dev.fugu.companion.client.lounge.RouletteLayoutMath.Point;
import dev.fugu.companion.client.lounge.RouletteLayoutMath.RouletteLayout;
import dev.fugu.companion.client.lounge.RouletteSnapshot;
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

/** Automated real-client OpenGL scenario for B-197 European Roulette 3D & Companion UI. */
public final class LoungeRouletteUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final int EXPECTED_SCREENSHOTS = 7;

    private static final BlockPos ROULETTE_SUPPORT_POS = new BlockPos(10003, 149, 10000);

    private record BetSpec(String spotId, long chipCoins) {}

    private static final List<BetSpec> REAL_BETS = List.of(
            new BetSpec("S_17", 500L),
            new BetSpec("H_14_17", 1_000L),
            new BetSpec("C_1_2_4_5", 500L),
            new BetSpec("DOZ_1", 1_000L),
            new BetSpec("RED", 5_000L));
    private static final long REAL_BETS_TOTAL = 8_000L;

    private static final List<BetSpec> PRACTICE_BETS = List.of(
            new BetSpec("S_0", 500L),
            new BetSpec("ST_1_2_3", 1_000L),
            new BetSpec("L_1_6", 1_000L),
            new BetSpec("COL_3", 5_000L),
            new BetSpec("LOW", 10_000L));
    private static final long PRACTICE_BETS_TOTAL = 17_500L;

    private enum Phase {
        JOIN_AND_PREPARE,
        BUY_ROULETTE_SEND,
        BUY_ROULETTE_WAIT,
        PLACE_ROULETTE_TABLE,
        PLACE_ROULETTE_WAIT,
        WORLD_SHOT_WAIT,
        WORLD_SHOT,
        LAUNCHER_SEND,
        LAUNCHER_PLAY_WAIT,
        LAUNCHER_PLAY_SHOT,
        LAUNCHER_CUSTOM_WAIT,
        LAUNCHER_CUSTOM_SHOT,
        ROULETTE_OPEN_REAL_WAIT,
        ROULETTE_REAL_PLACE_BETS,
        ROULETTE_REAL_WAIT_BETS,
        ROULETTE_REAL_HOVER_SHOT,
        ROULETTE_SPIN_SEND,
        ROULETTE_MID_SPIN_WAIT,
        ROULETTE_MID_SPIN_SHOT,
        ROULETTE_RESULT_WAIT,
        ROULETTE_RESULT_SHOT,
        ROULETTE_PRACTICE_SWITCH_SEND,
        ROULETTE_PRACTICE_SWITCH_WAIT,
        ROULETTE_PRACTICE_PLACE_BETS,
        ROULETTE_PRACTICE_WAIT_BETS,
        ROULETTE_PRACTICE_SHOT,
        LEAVE_ROULETTE_WAIT,
        CLEANUP_ROULETTE,
        CLEANUP_INVENTORY,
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
    private int betIndex;
    private int packWaitTicks;
    private boolean packAccepted;
    private boolean lifeModeSent;
    private boolean arenaConfirmed;
    private boolean roulettePlaced;
    private String rouletteInstallId = "";
    private boolean finished;
    private int failFlushTicks = -1;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LoungeRouletteUiBotScenario(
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
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            if (!"lounge-roulette-ui".equals(scenario)) {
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
            case BUY_ROULETTE_SEND -> tickBuyRouletteSend(client);
            case BUY_ROULETTE_WAIT -> tickBuyRouletteWait(client, now);
            case PLACE_ROULETTE_TABLE -> tickPlaceRouletteTable(client);
            case PLACE_ROULETTE_WAIT -> tickPlaceRouletteWait(client, now);
            case WORLD_SHOT_WAIT -> tickWorldShotWait();
            case WORLD_SHOT -> tickWorldShot(client, now);
            case LAUNCHER_SEND -> tickLauncherSend(client);
            case LAUNCHER_PLAY_WAIT -> tickLauncherPlayWait(client);
            case LAUNCHER_PLAY_SHOT -> tickLauncherPlayShot(client, now);
            case LAUNCHER_CUSTOM_WAIT -> tickLauncherCustomWait(client);
            case LAUNCHER_CUSTOM_SHOT -> tickLauncherCustomShot(client, now);
            case ROULETTE_OPEN_REAL_WAIT -> tickRouletteOpenRealWait(client);
            case ROULETTE_REAL_PLACE_BETS -> tickPlaceBetsStep(
                    client, REAL_BETS, Phase.ROULETTE_REAL_WAIT_BETS);
            case ROULETTE_REAL_WAIT_BETS -> tickWaitBetsAndHover(
                    client,
                    REAL_BETS_TOTAL,
                    REAL_BETS.size(),
                    "H_23_26",
                    Phase.ROULETTE_REAL_HOVER_SHOT);
            case ROULETTE_REAL_HOVER_SHOT -> tickRouletteRealHoverShot(client, now);
            case ROULETTE_SPIN_SEND -> tickRouletteSpinSend(client);
            case ROULETTE_MID_SPIN_WAIT -> tickRouletteMidSpinWait(client);
            case ROULETTE_MID_SPIN_SHOT -> tickRouletteMidSpinShot(client, now);
            case ROULETTE_RESULT_WAIT -> tickRouletteResultWait(client);
            case ROULETTE_RESULT_SHOT -> tickRouletteResultShot(client, now);
            case ROULETTE_PRACTICE_SWITCH_SEND -> tickPracticeSwitchSend(client);
            case ROULETTE_PRACTICE_SWITCH_WAIT -> tickPracticeSwitchWait(client);
            case ROULETTE_PRACTICE_PLACE_BETS -> tickPlaceBetsStep(
                    client, PRACTICE_BETS, Phase.ROULETTE_PRACTICE_WAIT_BETS);
            case ROULETTE_PRACTICE_WAIT_BETS -> tickWaitBetsAndHover(
                    client,
                    PRACTICE_BETS_TOTAL,
                    PRACTICE_BETS.size(),
                    "C_16_17_19_20",
                    Phase.ROULETTE_PRACTICE_SHOT);
            case ROULETTE_PRACTICE_SHOT -> tickRoulettePracticeShot(client, now);
            case LEAVE_ROULETTE_WAIT -> tickLeaveRouletteWait(client);
            case CLEANUP_ROULETTE -> tickCleanupRoulette(client);
            case CLEANUP_INVENTORY -> tickCleanupInventory(client);
            case FINISH -> tickFinish(client, now);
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
        // Seed both bot balance and treasury solvency via real Jobs progressive tax
        sendCommand(client, "fugujobs grant " + user + " 700000");
        subTicks = 0;
        tickWait = 20;
        phase = Phase.BUY_ROULETTE_SEND;
    }

    private void tickBuyRouletteSend(Minecraft client) {
        // B-238: /lounge buy is a paid 2-step purchase; bots use the admin give path.
        sendCommand(client, "lounge admin give roulette");
        subTicks = 0;
        phase = Phase.BUY_ROULETTE_WAIT;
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
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 facing 10003.5 149.5 10000.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.PLACE_ROULETTE_TABLE;
    }

    private void tickPlaceRouletteTable(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for roulette table placement");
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
        sendCommand(client, "tp " + user + " 9999.8 150.9 10003.3 facing 10003.5 150.5 10000.5");
        subTicks = 0;
        tickWait = 40;
        phase = Phase.WORLD_SHOT_WAIT;
    }

    private void tickWorldShotWait() {
        subTicks++;
        if (subTicks >= 10) {
            subTicks = 0;
            phase = Phase.WORLD_SHOT;
        }
    }

    private void tickWorldShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "01-world-roulette-table-3d.png");
        recordPass("world_3d_roulette_shot", "packAccepted=" + packAccepted, now);
        sendCommand(client, "tp " + user + " 10001.5 150 10000.5 facing 10003.5 150.8 10000.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.LAUNCHER_SEND;
    }

    private void tickLauncherSend(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "lounge menu");
        subTicks = 0;
        phase = Phase.LAUNCHER_PLAY_WAIT;
    }

    private void tickLauncherPlayWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguLoungeScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            if (snap.open()
                    && snap.hasLauncher()
                    && "ROULETTE_TABLE".equalsIgnoreCase(snap.furnitureType())
                    && "PLAY".equalsIgnoreCase(snap.activeTab())) {
                rouletteInstallId = snap.installId();
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 5;
                phase = Phase.LAUNCHER_PLAY_SHOT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 80) {
            sendCommand(client, "lounge menu");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("FuguLoungeScreen PLAY tab did not open for ROULETTE_TABLE");
        }
    }

    private void tickLauncherPlayShot(Minecraft client, long now) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-lounge-launcher-roulette-play.png");
        recordPass("roulette_launcher_play_shot", "installId=" + rouletteInstallId, now);
        if (!LoungeNetworking.sendAction(LoungeAction.openTab(rouletteInstallId, "CUSTOM"))) {
            throw new IllegalStateException("Failed to send OPEN_TAB CUSTOM action");
        }
        subTicks = 0;
        phase = Phase.LAUNCHER_CUSTOM_WAIT;
    }

    private void tickLauncherCustomWait(Minecraft client) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        LoungeSnapshot snap = screen.currentSnapshot();
        if ("CUSTOM".equalsIgnoreCase(snap.activeTab())) {
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            subTicks = 0;
            tickWait = 5;
            phase = Phase.LAUNCHER_CUSTOM_SHOT;
            return;
        }
        subTicks++;
        if (subTicks == 60) {
            LoungeNetworking.sendAction(LoungeAction.openTab(rouletteInstallId, "CUSTOM"));
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "FuguLoungeScreen did not switch to CUSTOM tab, tab=" + snap.activeTab());
        }
    }

    private void tickLauncherCustomShot(Minecraft client, long now) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-lounge-launcher-roulette-custom.png");
        recordPass("roulette_launcher_custom_shot", "theme=" + screen.currentSnapshot().feltTheme(), now);
        if (!LoungeNetworking.sendAction(LoungeAction.startOrOpen(rouletteInstallId))) {
            throw new IllegalStateException("Failed to open FuguRouletteScreen from launcher");
        }
        subTicks = 0;
        phase = Phase.ROULETTE_OPEN_REAL_WAIT;
    }

    private void tickRouletteOpenRealWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguRouletteScreen screen) {
            RouletteSnapshot snap = screen.currentSnapshot();
            if (snap.open()
                    && rouletteInstallId.equals(snap.installId())
                    && !snap.practiceMode()
                    && snap.playerBalanceMinor() >= REAL_BETS_TOTAL * 100L) {
                screen.setSelectedChipCoins(500L);
                betIndex = 0;
                subTicks = 0;
                tickWait = 2;
                phase = Phase.ROULETTE_REAL_PLACE_BETS;
                return;
            }
        }
        subTicks++;
        if (subTicks == 100 && client.gui.screen() instanceof FuguLoungeScreen) {
            LoungeNetworking.sendAction(LoungeAction.startOrOpen(rouletteInstallId));
        }
        if (subTicks > 350) {
            throw new IllegalStateException("FuguRouletteScreen did not open in real-coin mode with balance");
        }
    }

    private void tickPlaceBetsStep(Minecraft client, List<BetSpec> specs, Phase nextWaitPhase) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        if (betIndex >= specs.size()) {
            subTicks = 0;
            phase = nextWaitPhase;
            return;
        }
        BetSpec spec = specs.get(betIndex);
        if (!LoungeNetworking.sendRouletteAction(
                RouletteAction.placeBet(rouletteInstallId, spec.spotId(), spec.chipCoins()))) {
            throw new IllegalStateException("Failed to send placeBet for " + spec.spotId());
        }
        betIndex++;
        // Space out bets by 2 ticks (100ms) so RouletteCompanionBridge 35ms cooldown never drops one
        tickWait = 2;
        if (betIndex >= specs.size()) {
            subTicks = 0;
            phase = nextWaitPhase;
        }
    }

    private void tickWaitBetsAndHover(
            Minecraft client,
            long expectedTotalUnits,
            int expectedSpotCount,
            String hoverSpotId,
            Phase shotPhase) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        RouletteSnapshot snap = screen.currentSnapshot();
        if (snap.viewerTotalBetUnits() == expectedTotalUnits && snap.bets().size() >= expectedSpotCount) {
            RouletteLayout layout = screen.computeLayout();
            Point anchor = RouletteLayoutMath.spotAnchor(layout, hoverSpotId);
            if (anchor == null) {
                throw new IllegalStateException("Missing RouletteLayoutMath.spotAnchor for " + hoverSpotId);
            }
            moveMouseToGuiPos(client, screen, anchor.x(), anchor.y());
            subTicks = 0;
            tickWait = 5;
            phase = shotPhase;
            return;
        }
        subTicks++;
        if (subTicks > 250) {
            throw new IllegalStateException(
                    "Timed out waiting for bets total=" + expectedTotalUnits
                            + " actual=" + snap.viewerTotalBetUnits()
                            + " banner=" + snap.statusBanner());
        }
    }

    private void tickRouletteRealHoverShot(Minecraft client, long now) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        Point anchor = RouletteLayoutMath.spotAnchor(screen.computeLayout(), "H_23_26");
        if (anchor != null) {
            moveMouseToGuiPos(client, screen, anchor.x(), anchor.y());
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "04-roulette-betting-hover-split.png");
        RouletteSnapshot snap = screen.currentSnapshot();
        recordPass(
                "roulette_real_hover_shot",
                "total=" + snap.viewerTotalBetUnits() + ",hover=H_23_26,chip=" + screen.selectedChipCoins(),
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.ROULETTE_SPIN_SEND;
    }

    private void tickRouletteSpinSend(Minecraft client) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        if (!LoungeNetworking.sendRouletteAction(RouletteAction.spin(rouletteInstallId))) {
            throw new IllegalStateException("Failed to send RouletteAction.spin");
        }
        subTicks = 0;
        phase = Phase.ROULETTE_MID_SPIN_WAIT;
    }

    private void tickRouletteMidSpinWait(Minecraft client) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        RouletteSnapshot snap = screen.currentSnapshot();
        if ("SPINNING".equalsIgnoreCase(snap.phase())) {
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            subTicks = 0;
            tickWait = 22;
            phase = Phase.ROULETTE_MID_SPIN_SHOT;
            return;
        }
        if ("TREASURY_INSUFFICIENT".equalsIgnoreCase(snap.lastEventKind())) {
            throw new IllegalStateException("Spin rejected: " + snap.statusBanner());
        }
        subTicks++;
        if (subTicks > 250) {
            throw new IllegalStateException(
                    "Timed out waiting for mid-spin phase=SPINNING, actual="
                            + snap.phase() + " elapsed=" + snap.spinElapsedTicks()
                            + " event=" + snap.lastEventKind());
        }
    }

    private void tickRouletteMidSpinShot(Minecraft client, long now) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-roulette-mid-spin-wheel.png");
        RouletteSnapshot snap = screen.currentSnapshot();
        recordPass(
                "roulette_mid_spin_shot",
                "elapsed=" + snap.spinElapsedTicks() + "/" + snap.spinTotalTicks(),
                now);
        subTicks = 0;
        phase = Phase.ROULETTE_RESULT_WAIT;
    }

    private void tickRouletteResultWait(Minecraft client) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        RouletteSnapshot snap = screen.currentSnapshot();
        if ("RESULT".equalsIgnoreCase(snap.phase()) && snap.winningNumber() >= 0) {
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.ROULETTE_RESULT_SHOT;
            return;
        }
        subTicks++;
        if (subTicks > 350) {
            throw new IllegalStateException(
                    "Timed out waiting for RESULT phase, actual=" + snap.phase());
        }
    }

    private void tickRouletteResultShot(Minecraft client, long now) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-roulette-result-celebration.png");
        RouletteSnapshot snap = screen.currentSnapshot();
        recordPass(
                "roulette_result_shot",
                "win=" + snap.winningNumber() + ",payout=" + snap.viewerLastPayoutUnits(),
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.ROULETTE_PRACTICE_SWITCH_SEND;
    }

    private void tickPracticeSwitchSend(Minecraft client) {
        requireRouletteScreen(client);
        if (!LoungeNetworking.sendRouletteAction(RouletteAction.setMode(rouletteInstallId, true))) {
            throw new IllegalStateException("Failed to send RouletteAction.setMode(practice=true)");
        }
        subTicks = 0;
        phase = Phase.ROULETTE_PRACTICE_SWITCH_WAIT;
    }

    private void tickPracticeSwitchWait(Minecraft client) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        RouletteSnapshot snap = screen.currentSnapshot();
        if (snap.practiceMode()) {
            screen.setSelectedChipCoins(1_000L);
            betIndex = 0;
            subTicks = 0;
            tickWait = 2;
            phase = Phase.ROULETTE_PRACTICE_PLACE_BETS;
            return;
        }
        subTicks++;
        if (subTicks == 60) {
            LoungeNetworking.sendRouletteAction(RouletteAction.setMode(rouletteInstallId, true));
        }
        if (subTicks > 250) {
            throw new IllegalStateException("Timed out waiting for practice mode switch");
        }
    }

    private void tickRoulettePracticeShot(Minecraft client, long now) {
        FuguRouletteScreen screen = requireRouletteScreen(client);
        Point anchor = RouletteLayoutMath.spotAnchor(screen.computeLayout(), "C_16_17_19_20");
        if (anchor != null) {
            moveMouseToGuiPos(client, screen, anchor.x(), anchor.y());
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "07-roulette-practice-mode.png");
        RouletteSnapshot snap = screen.currentSnapshot();
        recordPass(
                "roulette_practice_mode_shot",
                "practice=" + snap.practiceMode() + ",total=" + snap.viewerTotalBetUnits() + ",hover=C_16_17_19_20",
                now);
        LoungeNetworking.sendRouletteAction(RouletteAction.leaveTable(rouletteInstallId));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.LEAVE_ROULETTE_WAIT;
    }

    private void tickLeaveRouletteWait(Minecraft client) {
        if (!RouletteClientState.get().current().open()
                && !LoungeClientState.get().current().open()
                && client.gui.screen() == null) {
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CLEANUP_ROULETTE;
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

    private void tickCleanupRoulette(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "tp " + user + " 10001.5 150 10000.5");
        if (rouletteInstallId != null && !rouletteInstallId.isEmpty()) {
            sendCommand(client, "lounge remove " + rouletteInstallId);
        } else {
            sendCommand(client, "lounge remove near");
        }
        roulettePlaced = false;
        tickWait = 8;
        phase = Phase.CLEANUP_INVENTORY;
    }

    private void tickCleanupInventory(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "clear " + user);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SCREENSHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SCREENSHOTS + " screenshots, recorded " + screenshots.size());
        }
        recordPass("cleanup", "screenshots=" + screenshots.size(), now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private FuguLoungeScreen requireLoungeScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguLoungeScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguLoungeScreen at phase=" + phase + ", actual=" + client.gui.screen());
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
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot lounge-roulette-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        bestEffortCleanupOnFailure(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report/summary", ex);
        }
        failFlushTicks = 8;
    }

    private void bestEffortCleanupOnFailure(Minecraft client) {
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            sendCommand(client, "lounge roulette leave");
            sendCommand(client, "lounge leave");
            if (roulettePlaced || (rouletteInstallId != null && !rouletteInstallId.isEmpty())) {
                sendCommand(client, "tp " + user + " 10001.5 150 10000.5");
                sendCommand(client, (rouletteInstallId != null && !rouletteInstallId.isEmpty())
                        ? "lounge remove " + rouletteInstallId
                        : "lounge remove near");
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
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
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
        String json = sb.toString();
        Files.writeString(dir.resolve("report.json"), json, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("summary.json"), json, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report/summary to {} (status={})", dir, status);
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
