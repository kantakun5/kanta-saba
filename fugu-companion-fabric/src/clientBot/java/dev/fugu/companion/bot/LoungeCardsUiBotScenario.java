package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.lounge.LoungeAction;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.LoungeSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeSnapshot.TableView;
import dev.fugu.companion.fabric.client.lounge.FuguCardTableScreen;
import dev.fugu.companion.fabric.client.lounge.FuguLoungeScreen;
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

/** Automated real-client OpenGL scenario for B-191 Lounge Card Table & Poker Companion UI. */
public final class LoungeCardsUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final int EXPECTED_SCREENSHOTS = 8;

    private static final BlockPos CARD_SUPPORT_POS = new BlockPos(10003, 149, 10000);
    private static final BlockPos POKER_SUPPORT_POS = new BlockPos(10003, 149, 10005);

    private enum Phase {
        JOIN_AND_PREPARE,
        BUY_CARD_SEND,
        BUY_CARD_WAIT,
        BUY_POKER_WAIT,
        PLACE_CARD_TABLE,
        PLACE_CARD_WAIT,
        PLACE_POKER_TABLE,
        PLACE_POKER_WAIT,
        WORLD_SHOT_WAIT,
        WORLD_SHOT,
        CARD_LAUNCHER_SEND,
        CARD_LAUNCHER_PLAY_WAIT,
        CARD_LAUNCHER_PLAY_SHOT,
        CARD_LAUNCHER_CUSTOM_WAIT,
        CARD_LAUNCHER_CUSTOM_SHOT,
        POKER_LAUNCHER_SEND,
        POKER_LAUNCHER_WAIT,
        POKER_LAUNCHER_SHOT,
        POKER_START_WAIT_BOTS,
        POKER_TABLE_WAIT,
        POKER_TABLE_SHOT,
        LEAVE_POKER_WAIT,
        UNO_START_SEND,
        UNO_TABLE_WAIT,
        UNO_TABLE_SHOT,
        LEAVE_UNO_WAIT,
        DAIFUGO_TABLE_WAIT,
        DAIFUGO_TABLE_SHOT,
        LEAVE_DAIFUGO_WAIT,
        SEVENS_TABLE_WAIT,
        SEVENS_TABLE_SHOT,
        LEAVE_SEVENS_WAIT,
        CLEANUP_CARD,
        CLEANUP_POKER,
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
    private int packWaitTicks;
    private boolean packAccepted;
    private boolean lifeModeSent;
    private boolean arenaConfirmed;
    private boolean cardPlaced;
    private boolean pokerPlaced;
    private String cardInstallId = "";
    private String pokerInstallId = "";
    private boolean finished;
    private int failFlushTicks = -1;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LoungeCardsUiBotScenario(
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
            if (!"lounge-cards-ui".equals(scenario)) {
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
            case BUY_CARD_SEND -> tickBuyCardSend(client);
            case BUY_CARD_WAIT -> tickBuyCardWait(client, now);
            case BUY_POKER_WAIT -> tickBuyPokerWait(client, now);
            case PLACE_CARD_TABLE -> tickPlaceCardTable(client);
            case PLACE_CARD_WAIT -> tickPlaceCardWait(client, now);
            case PLACE_POKER_TABLE -> tickPlacePokerTable(client);
            case PLACE_POKER_WAIT -> tickPlacePokerWait(client, now);
            case WORLD_SHOT_WAIT -> tickWorldShotWait();
            case WORLD_SHOT -> tickWorldShot(client, now);
            case CARD_LAUNCHER_SEND -> tickCardLauncherSend(client);
            case CARD_LAUNCHER_PLAY_WAIT -> tickCardLauncherPlayWait(client);
            case CARD_LAUNCHER_PLAY_SHOT -> tickCardLauncherPlayShot(client, now);
            case CARD_LAUNCHER_CUSTOM_WAIT -> tickCardLauncherCustomWait(client);
            case CARD_LAUNCHER_CUSTOM_SHOT -> tickCardLauncherCustomShot(client, now);
            case POKER_LAUNCHER_SEND -> tickPokerLauncherSend(client);
            case POKER_LAUNCHER_WAIT -> tickPokerLauncherWait(client);
            case POKER_LAUNCHER_SHOT -> tickPokerLauncherShot(client, now);
            case POKER_START_WAIT_BOTS -> tickPokerStartWaitBots(client);
            case POKER_TABLE_WAIT -> tickPokerTableWait(client);
            case POKER_TABLE_SHOT -> tickPokerTableShot(client, now);
            case LEAVE_POKER_WAIT -> tickLeaveWait(client, Phase.UNO_START_SEND, "leave_poker");
            case UNO_START_SEND -> tickUnoStartSend(client);
            case UNO_TABLE_WAIT -> tickCardTableWait(client, "UNO", Phase.UNO_TABLE_SHOT, "UNO");
            case UNO_TABLE_SHOT -> tickCardTableShot(
                    client, now, "05-uno-card-table-ui.png", "uno_card_table_shot", Phase.LEAVE_UNO_WAIT);
            case LEAVE_UNO_WAIT -> tickLeaveAndStart(client, "lounge play daifugo solo", Phase.DAIFUGO_TABLE_WAIT);
            case DAIFUGO_TABLE_WAIT -> tickCardTableWait(client, "DAIFUGO", Phase.DAIFUGO_TABLE_SHOT, "Daifugo");
            case DAIFUGO_TABLE_SHOT -> tickCardTableShot(
                    client, now, "06-daifugo-card-table-ui.png", "daifugo_card_table_shot", Phase.LEAVE_DAIFUGO_WAIT);
            case LEAVE_DAIFUGO_WAIT -> tickLeaveAndStart(client, "lounge play sevens solo", Phase.SEVENS_TABLE_WAIT);
            case SEVENS_TABLE_WAIT -> tickCardTableWait(client, "SEVENS", Phase.SEVENS_TABLE_SHOT, "Sevens");
            case SEVENS_TABLE_SHOT -> tickCardTableShot(
                    client, now, "07-sevens-board-table-ui.png", "sevens_board_table_shot", Phase.LEAVE_SEVENS_WAIT);
            case LEAVE_SEVENS_WAIT -> tickLeaveWait(client, Phase.CLEANUP_CARD, "leave_sevens");
            case CLEANUP_CARD -> tickCleanupCard(client);
            case CLEANUP_POKER -> tickCleanupPoker(client);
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
        sendCommand(client, "fugujobs grant " + user + " 50000");
        subTicks = 0;
        tickWait = 12;
        phase = Phase.BUY_CARD_SEND;
    }

    private void tickBuyCardSend(Minecraft client) {
        // B-238: /lounge buy is a paid 2-step purchase; bots use the admin give path.
        sendCommand(client, "lounge admin give card");
        subTicks = 0;
        phase = Phase.BUY_CARD_WAIT;
    }

    private void tickBuyCardWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.SPRUCE_SLAB);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 300) {
                throw new IllegalStateException("Card Table item (spruce_slab) not received after /lounge admin give card");
            }
            return;
        }
        recordPass("buy_card_table", "slot=" + slot, now);
        sendCommand(client, "lounge admin give poker");
        subTicks = 0;
        phase = Phase.BUY_POKER_WAIT;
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
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 facing 10003.5 149.5 10000.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.PLACE_CARD_TABLE;
    }

    private void tickPlaceCardTable(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for card table placement");
        }
        int slot = findHotbarSlot(player, Items.SPRUCE_SLAB);
        if (slot < 0) {
            throw new IllegalStateException("Card Table item missing before placement");
        }
        player.getInventory().setSelectedSlot(slot);
        clearClientChat(client);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10003.5, 150.0, 10000.5),
                        Direction.UP,
                        CARD_SUPPORT_POS,
                        false));
        subTicks = 0;
        phase = Phase.PLACE_CARD_WAIT;
    }

    private void tickPlaceCardWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.SPRUCE_SLAB);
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
                                CARD_SUPPORT_POS,
                                false));
            }
            if (subTicks > 300) {
                throw new IllegalStateException("Card Table item was not consumed on placement");
            }
            return;
        }
        cardPlaced = true;
        recordPass("place_card_table", "placed at 10003,150,10000", now);
        sendCommand(client, "tp " + user + " 10000.5 150 10005.5 facing 10003.5 149.5 10005.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.PLACE_POKER_TABLE;
    }

    private void tickPlacePokerTable(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for poker table placement");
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
        player.getInventory().setSelectedSlot(8);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "tp " + user + " 9996.8 150 10003.5 facing 10003.0 150.6 10003.5");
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
        captureScreenshot(client, "01-world-card-and-poker-tables-3d.png");
        recordPass("world_3d_tables_shot", "packAccepted=" + packAccepted, now);
        sendCommand(client, "tp " + user + " 10001.5 150 10000.5 facing 10003.0 150.8 10000.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CARD_LAUNCHER_SEND;
    }

    private void tickCardLauncherSend(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "lounge menu");
        subTicks = 0;
        phase = Phase.CARD_LAUNCHER_PLAY_WAIT;
    }

    private void tickCardLauncherPlayWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguLoungeScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            if (snap.open()
                    && snap.hasLauncher()
                    && "CARD_TABLE".equalsIgnoreCase(snap.furnitureType())
                    && "PLAY".equalsIgnoreCase(snap.activeTab())) {
                cardInstallId = snap.installId();
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 5;
                phase = Phase.CARD_LAUNCHER_PLAY_SHOT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 80) {
            sendCommand(client, "lounge menu");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("FuguLoungeScreen PLAY tab did not open for CARD_TABLE");
        }
    }

    private void tickCardLauncherPlayShot(Minecraft client, long now) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-lounge-launcher-play-tab.png");
        recordPass("card_launcher_play_shot", "installId=" + cardInstallId, now);
        if (!LoungeNetworking.sendAction(LoungeAction.openTab(cardInstallId, "CUSTOM"))) {
            throw new IllegalStateException("Failed to send OPEN_TAB CUSTOM action");
        }
        subTicks = 0;
        phase = Phase.CARD_LAUNCHER_CUSTOM_WAIT;
    }

    private void tickCardLauncherCustomWait(Minecraft client) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        LoungeSnapshot snap = screen.currentSnapshot();
        if ("CUSTOM".equalsIgnoreCase(snap.activeTab())) {
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            subTicks = 0;
            tickWait = 5;
            phase = Phase.CARD_LAUNCHER_CUSTOM_SHOT;
            return;
        }
        subTicks++;
        if (subTicks == 60) {
            LoungeNetworking.sendAction(LoungeAction.openTab(cardInstallId, "CUSTOM"));
        }
        if (subTicks > 300) {
            throw new IllegalStateException("FuguLoungeScreen did not switch to CUSTOM tab, tab=" + snap.activeTab());
        }
    }

    private void tickCardLauncherCustomShot(Minecraft client, long now) {
        FuguLoungeScreen screen = requireLoungeScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-lounge-launcher-custom-tab.png");
        recordPass("card_launcher_custom_shot", "theme=" + screen.currentSnapshot().feltTheme(), now);
        closeCurrentScreen(client);
        sendCommand(client, "tp " + user + " 10001.5 150 10005.5 facing 10003.0 150.8 10005.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.POKER_LAUNCHER_SEND;
    }

    private void tickPokerLauncherSend(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Previous FuguLoungeScreen did not close");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "lounge menu");
        subTicks = 0;
        phase = Phase.POKER_LAUNCHER_WAIT;
    }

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
        FuguLoungeScreen screen = requireLoungeScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-lounge-launcher-poker-play.png");
        recordPass("poker_launcher_play_shot", "installId=" + pokerInstallId, now);
        if (!LoungeNetworking.sendAction(LoungeAction.toggleBots(pokerInstallId, true, 3))) {
            throw new IllegalStateException("Failed to enable AI bots on poker table");
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.POKER_START_WAIT_BOTS;
    }

    private void tickPokerStartWaitBots(Minecraft client) {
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
                    && !tv.viewerHand().isEmpty()) {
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
        FuguCardTableScreen screen = requireCardTableScreen(client);
        TableView tv = screen.currentSnapshot().table();
        if (tv == null || !isPokerGameType(tv.gameType())) {
            throw new IllegalStateException("Expected POKER TableView before screenshot");
        }
        if (tv.viewerHand().size() != 2) {
            throw new IllegalStateException("Expected 2 Poker hole cards, got " + tv.viewerHand().size());
        }
        boolean showdown = "SHOWDOWN".equalsIgnoreCase(tv.phase()) || "FINISHED".equalsIgnoreCase(tv.phase());
        if (!showdown) {
            for (SeatView seat : tv.seats()) {
                if (!seat.viewer() && !seat.revealedCards().isEmpty()) {
                    throw new IllegalStateException(
                            "Anti-cheat violation: opponent hole cards leaked for seat " + seat.name());
                }
            }
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "08-poker-dedicated-table-ui.png");
        recordPass(
                "poker_dedicated_table_shot",
                "hand=" + tv.viewerHand().size() + ",seats=" + tv.seats().size() + ",phase=" + tv.phase(),
                now);
        sendCommand(client, "lounge leave");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.LEAVE_POKER_WAIT;
    }

    private void tickLeaveWait(Minecraft client, Phase nextPhase, String label) {
        if (!LoungeClientState.get().current().open() && client.gui.screen() == null) {
            subTicks = 0;
            tickWait = 4;
            phase = nextPhase;
            return;
        }
        subTicks++;
        if (subTicks == 40) {
            closeCurrentScreen(client);
            sendCommand(client, "lounge leave");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("Timed out waiting for screen close on " + label);
        }
    }

    private void tickUnoStartSend(Minecraft client) {
        sendCommand(client, "tp " + user + " 10001.5 150 10000.5 facing 10003.0 150.8 10000.5");
        sendCommand(client, "lounge play uno solo");
        subTicks = 0;
        phase = Phase.UNO_TABLE_WAIT;
    }

    private void tickLeaveAndStart(Minecraft client, String playCmd, Phase waitPhase) {
        if (!LoungeClientState.get().current().open() && client.gui.screen() == null) {
            sendCommand(client, playCmd);
            subTicks = 0;
            phase = waitPhase;
            return;
        }
        subTicks++;
        if (subTicks == 40) {
            closeCurrentScreen(client);
            sendCommand(client, "lounge leave");
        }
        if (subTicks > 300) {
            throw new IllegalStateException("Timed out leaving previous card game before: " + playCmd);
        }
    }

    private void tickCardTableWait(
            Minecraft client, String expectedGameType, Phase shotPhase, String label) {
        if (client.gui.screen() instanceof FuguCardTableScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            TableView tv = snap.table();
            if (snap.open()
                    && tv != null
                    && expectedGameType.equalsIgnoreCase(tv.gameType())
                    && !tv.viewerHand().isEmpty()) {
                moveMouseToGuiPos(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 15;
                phase = shotPhase;
                return;
            }
        }
        subTicks++;
        if (subTicks > 350) {
            throw new IllegalStateException("FuguCardTableScreen did not open for " + label);
        }
    }

    private void tickCardTableShot(
            Minecraft client, long now, String fileName, String stepName, Phase leavePhase) {
        FuguCardTableScreen screen = requireCardTableScreen(client);
        TableView tv = screen.currentSnapshot().table();
        if (tv == null || tv.viewerHand().isEmpty()) {
            throw new IllegalStateException("Missing viewerHand for " + stepName);
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, fileName);
        recordPass(stepName, "game=" + tv.gameType() + ",hand=" + tv.viewerHand().size(), now);
        sendCommand(client, "lounge leave");
        subTicks = 0;
        tickWait = 4;
        phase = leavePhase;
    }

    private void tickCleanupCard(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "tp " + user + " 10001.5 150 10000.5");
        if (cardInstallId != null && !cardInstallId.isEmpty()) {
            sendCommand(client, "lounge remove " + cardInstallId);
        } else {
            sendCommand(client, "lounge remove near");
        }
        cardPlaced = false;
        tickWait = 8;
        phase = Phase.CLEANUP_POKER;
    }

    private void tickCleanupPoker(Minecraft client) {
        sendCommand(client, "tp " + user + " 10001.5 150 10005.5");
        if (pokerInstallId != null && !pokerInstallId.isEmpty()) {
            sendCommand(client, "lounge remove " + pokerInstallId);
        } else {
            sendCommand(client, "lounge remove near");
        }
        pokerPlaced = false;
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

    private FuguCardTableScreen requireCardTableScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguCardTableScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguCardTableScreen at phase=" + phase + ", actual=" + client.gui.screen());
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
        LOG.error("clientBot lounge-cards-ui failed at phase={}: {}", phase, msg, t);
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
            if (cardPlaced || (cardInstallId != null && !cardInstallId.isEmpty())) {
                sendCommand(client, "tp " + user + " 10001.5 150 10000.5");
                sendCommand(client, (cardInstallId != null && !cardInstallId.isEmpty())
                        ? "lounge remove " + cardInstallId
                        : "lounge remove near");
            }
            if (pokerPlaced || (pokerInstallId != null && !pokerInstallId.isEmpty())) {
                sendCommand(client, "tp " + user + " 10001.5 150 10005.5");
                sendCommand(client, (pokerInstallId != null && !pokerInstallId.isEmpty())
                        ? "lounge remove " + pokerInstallId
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
        Path reportPath = dir.resolve("report.json");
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
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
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
