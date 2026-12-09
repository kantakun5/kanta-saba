package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.raid.RaidHudLayoutMath;
import dev.fugu.companion.client.raid.RaidHudLayoutMath.Layout;
import dev.fugu.companion.client.raid.RaidHudSnapshot;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated B-149 real-client OpenGL verification scenario covering:
 * /menu slot 50, /raid Lobby GUI, Tier 1 RaidHudOverlay + minimap, 2.0s lift charging banner,
 * 2F BOSS_ARENA boss banner + zero-overlap check, and RaidStatsGui after /raid leave.
 */
public final class RaidRebornBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;

    private enum Phase {
        JOIN_AND_PREPARE,
        MENU_OPEN_WAIT,
        MENU_HOVER_SHOT,
        LOBBY_OPEN_WAIT,
        LOBBY_HOVER_SHOT,
        RAID_ENTER_WAIT,
        RAID_ENTRANCE_SHOT,
        MAP_PARSE_WAIT,
        WALK_TO_LIFT,
        LIFT_RIGHT_CLICK,
        LIFT_CHARGE_SHOT_WAIT,
        WAIT_FLOOR2,
        WALK_TO_BOSS_ARENA,
        BOSS_ARENA_AIM,
        BOSS_ARENA_SHOT,
        LEAVE_RAID_WAIT,
        STATS_LOBBY_WAIT,
        STATS_OPEN_WAIT,
        STATS_SHOT,
        SHOWCASE_OPEN_WAIT,
        SHOWCASE_GALLERY_SHOT,
        SHOWCASE_HOVER_SHOT,
        SHOWCASE_HAND_WAIT,
        SHOWCASE_HAND_SINGULARITY_SHOT,
        SHOWCASE_HAND_MEDKIT_SHOT,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private record CellInfo(int floor, int x, int z, String type, Set<String> links) {
        String key() {
            return floor + ":" + x + "," + z;
        }
    }

    private record ElevatorInfo(int floor, int x, int y, int z, boolean up, boolean down) {}

    private record ParsedRaidMap(
            int floors,
            int floorSepX,
            int stride,
            Map<String, CellInfo> cells,
            List<ElevatorInfo> elevators) {}

    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;
    private static boolean mouseReflectionInit;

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
    private boolean prepSent;
    private int hoveredSlot = -1;
    private ParsedRaidMap parsedMap;
    private ElevatorInfo floor1Lift;
    private Vec3 bossCenter;
    private final List<Vec3> waypoints = new ArrayList<>();
    private int waypointIndex;
    private double lastProgressX;
    private double lastProgressZ;
    private int stallTicks;
    private int liftChargingObservedTicks;
    private int bossAimTicks;
    private boolean zeroOverlapVerified;

    public RaidRebornBotScenario(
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
                throw new IllegalStateException(
                        "Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            if (hasActiveOverlay(client)) {
                tickWait = Math.max(tickWait, 20);
                return;
            }
            if (!"raid-reborn".equals(scenario)) {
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
        failAndStop(
                client,
                new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case MENU_OPEN_WAIT -> tickMenuOpenWait(client);
            case MENU_HOVER_SHOT -> tickMenuHoverShot(client, now);
            case LOBBY_OPEN_WAIT -> tickLobbyOpenWait(client);
            case LOBBY_HOVER_SHOT -> tickLobbyHoverShot(client, now);
            case RAID_ENTER_WAIT -> tickRaidEnterWait(client);
            case RAID_ENTRANCE_SHOT -> tickRaidEntranceShot(client, now);
            case MAP_PARSE_WAIT -> tickMapParseWait(client);
            case WALK_TO_LIFT -> tickWalkToLift(client);
            case LIFT_RIGHT_CLICK -> tickLiftRightClick(client);
            case LIFT_CHARGE_SHOT_WAIT -> tickLiftChargeShotWait(client, now);
            case WAIT_FLOOR2 -> tickWaitFloor2(client);
            case WALK_TO_BOSS_ARENA -> tickWalkToBossArena(client);
            case BOSS_ARENA_AIM -> tickBossArenaAim(client);
            case BOSS_ARENA_SHOT -> tickBossArenaShot(client, now);
            case LEAVE_RAID_WAIT -> tickLeaveRaidWait(client, now);
            case STATS_LOBBY_WAIT -> tickStatsLobbyWait(client);
            case STATS_OPEN_WAIT -> tickStatsOpenWait(client);
            case STATS_SHOT -> tickStatsShot(client, now);
            case SHOWCASE_OPEN_WAIT -> tickShowcaseOpenWait(client);
            case SHOWCASE_GALLERY_SHOT -> tickShowcaseGalleryShot(client, now);
            case SHOWCASE_HOVER_SHOT -> tickShowcaseHoverShot(client, now);
            case SHOWCASE_HAND_WAIT -> tickShowcaseHandWait(client);
            case SHOWCASE_HAND_SINGULARITY_SHOT -> tickShowcaseHandSingularityShot(client, now);
            case SHOWCASE_HAND_MEDKIT_SHOT -> tickShowcaseHandMedkitShot(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        boolean arenaReady =
                Math.abs(player.getX() - ARENA_X) < 15.0
                        && Math.abs(player.getZ() - ARENA_Z) < 15.0
                        && player.getInventory().getItem(0).is(Items.DIAMOND_SWORD);
        if (!arenaReady && subTicks < 45) {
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
                throw new IllegalStateException("Failed to enter LIFE mode before raid scenario");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (!prepSent) {
            sendCommand(client, "raid end");
            sendCommand(client, "raid resetcd " + user);
            sendCommand(client, "fugu asyncreward 10000");
            prepSent = true;
            subTicks = 0;
            tickWait = 14;
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "menu chest");
        hoveredSlot = -1;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MENU_OPEN_WAIT;
    }

    private void tickMenuOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐメニュー");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "menu chest");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("/menu GUI did not open");
            }
            return;
        }
        int foundIdx = -1;
        Slot raidSlot = null;
        for (int i = 0; i < Math.min(54, chest.getMenu().slots.size()); i++) {
            Slot s = chest.getMenu().slots.get(i);
            if (s != null && s.hasItem() && s.getItem().is(Items.LODESTONE) && s.getItem().getHoverName().getString().contains("レイド")) {
                foundIdx = i;
                raidSlot = s;
                break;
            }
        }
        if (raidSlot == null) {
            throw new IllegalStateException("Expected LODESTONE レイド button in /menu chest");
        }
        hoveredSlot = foundIdx;
        hoverSlot(client, chest, raidSlot);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.MENU_HOVER_SHOT;
    }

    private void tickMenuHoverShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐメニュー");
        if (chest == null) {
            throw new IllegalStateException("/menu GUI closed before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlot);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("/menu raid slot missing before screenshot");
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-menu-with-raid.png");
        recordPass("menu_with_raid", "slot" + hoveredSlot + "=" + slot.getItem().getHoverName().getString(), now);
        closeCurrentScreen(client);
        sendCommand(client, "raid");
        hoveredSlot = -1;
        subTicks = 0;
        tickWait = 3;
        phase = Phase.LOBBY_OPEN_WAIT;
    }

    private void tickLobbyOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド ロビー");
        if (chest == null) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "raid");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("RaidLobbyGui did not open from /menu slot 50");
            }
            return;
        }
        Slot tier1Slot = slotAtIndex(chest, 11);
        Slot startSlot = slotAtIndex(chest, 42);
        if (tier1Slot == null || !tier1Slot.hasItem() || startSlot == null || !startSlot.hasItem()) {
            throw new IllegalStateException("RaidLobbyGui missing expected slots (11/42)");
        }
        hoveredSlot = 42;
        hoverSlot(client, chest, startSlot);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.LOBBY_HOVER_SHOT;
    }

    private void tickLobbyHoverShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド ロビー");
        if (chest == null) {
            throw new IllegalStateException("RaidLobbyGui closed before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlot);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("RaidLobbyGui hovered slot empty: " + hoveredSlot);
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-raid-lobby-gui.png");
        recordPass("raid_lobby_gui", "slot42=" + slot.getItem().getHoverName().getString(), now);
        closeCurrentScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        sendCommand(client, "raid start tier1 12345");
        subTicks = 0;
        tickWait = 5;
        phase = Phase.RAID_ENTER_WAIT;
    }

    private void tickRaidEnterWait(Minecraft client) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        boolean enteredWorld = player != null && Math.abs(player.getX() - ARENA_X) > 50.0;
        if (!snap.active() || snap.tier() != 1 || snap.mapCells().isEmpty() || !enteredWorld) {
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException(
                        "Timed out waiting for active Tier 1 raid + RaidHudState (active="
                                + snap.active()
                                + ", tier="
                                + snap.tier()
                                + ", cells="
                                + snap.mapCells().size()
                                + ", entered="
                                + enteredWorld
                                + ")");
            }
            return;
        }
        subTicks = 0;
        tickWait = 12;
        phase = Phase.RAID_ENTRANCE_SHOT;
    }

    private void tickRaidEntranceShot(Minecraft client, long now) {
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        if (!snap.active() || snap.tier() != 1 || snap.mapCells().isEmpty()) {
            throw new IllegalStateException("RaidHudState became inactive before entrance screenshot");
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "03-raid-hud-entrance.png");
        recordPass(
                "raid_hud_entrance",
                "tier=" + snap.tier() + " floorCount=" + snap.floorCount() + " mapCells=" + snap.mapCells().size(),
                now);
        clearClientChat(client);
        sendCommand(client, "raid map");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.MAP_PARSE_WAIT;
    }

    private void tickMapParseWait(Minecraft client) {
        ParsedRaidMap parsed = tryParseMapFromChat(client);
        if (parsed == null) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "raid map");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("Failed to parse /raid map output from client chat");
            }
            return;
        }
        this.parsedMap = parsed;
        this.floor1Lift =
                parsed.elevators().stream()
                        .filter(e -> e.floor() == 0 && e.up())
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("No 1F upward elevator in /raid map"));
        CellInfo entrance =
                parsed.cells().values().stream()
                        .filter(c -> c.floor() == 0 && "ENTRANCE".equals(c.type()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("No 1F ENTRANCE cell in /raid map"));
        CellInfo elevatorCell =
                parsed.cells().values().stream()
                        .filter(c -> c.floor() == 0 && "ELEVATOR".equals(c.type()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("No 1F ELEVATOR cell in /raid map"));
        List<CellInfo> path = bfsPath(parsed, 0, entrance, elevatorCell);
        buildWaypointsForPath(parsed, path, false);
        clearClientChat(client);
        subTicks = 0;
        stallTicks = 0;
        lastProgressX = client.player.getX();
        lastProgressZ = client.player.getZ();
        phase = Phase.WALK_TO_LIFT;
    }

    private void tickWalkToLift(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Vec3 padCenter = new Vec3(floor1Lift.x() + 0.5, 65.0, floor1Lift.z() + 0.5);
        double distToPad = Math.hypot(player.getX() - padCenter.x, player.getZ() - padCenter.z);
        if (distToPad <= 2.1 && waypointIndex >= waypoints.size() - 1) {
            releaseMovement(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.LIFT_RIGHT_CLICK;
            return;
        }
        boolean reachedAll = stepAlongWaypoints(client, player, 1.15, true);
        if (reachedAll || distToPad <= 2.1) {
            releaseMovement(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.LIFT_RIGHT_CLICK;
            return;
        }
        subTicks++;
        if (subTicks > 700) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "Timed out walking to 1F lift (pos=%.1f,%.1f dist=%.1f wp=%d/%d)",
                            player.getX(),
                            player.getZ(),
                            distToPad,
                            waypointIndex,
                            waypoints.size()));
        }
    }

    private void tickLiftRightClick(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        releaseMovement(client);
        player.getInventory().setSelectedSlot(0);
        Vec3 target = new Vec3(floor1Lift.x() + 0.5, floor1Lift.y() + 0.1, floor1Lift.z() + 0.5);
        aimAt(player, target);
        BlockPos buttonPos = new BlockPos(floor1Lift.x(), floor1Lift.y(), floor1Lift.z());
        BlockPos padPos =
                client.level.getBlockState(buttonPos).is(Blocks.POLISHED_BLACKSTONE_BUTTON)
                        ? buttonPos
                        : buttonPos.below();
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(target, Direction.UP, padPos, false));
        liftChargingObservedTicks = 0;
        subTicks = 0;
        phase = Phase.LIFT_CHARGE_SHOT_WAIT;
    }

    private void tickLiftChargeShotWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        if (snap.extractState() == RaidHudSnapshot.EXTRACT_LIFT_CHARGING) {
            liftChargingObservedTicks++;
            if (liftChargingObservedTicks <= 3) {
                return;
            }
            clearVanillaToasts(client);
            clearClientChat(client);
            captureScreenshot(client, "04-raid-lift-charging.png");
            recordPass(
                    "raid_lift_charging",
                    "extractState=" + snap.extractState() + " remMs=" + snap.extractRemainingMs(),
                    now);
            liftChargingObservedTicks = 0;
            subTicks = 0;
            phase = Phase.WAIT_FLOOR2;
            return;
        }
        liftChargingObservedTicks = 0;
        subTicks++;
        if (subTicks == 15 && player != null && client.level != null && client.gameMode != null) {
            Vec3 target = new Vec3(floor1Lift.x() + 0.5, floor1Lift.y() + 0.1, floor1Lift.z() + 0.5);
            aimAt(player, target);
            BlockPos buttonPos = new BlockPos(floor1Lift.x(), floor1Lift.y(), floor1Lift.z());
            BlockPos padPos =
                    client.level.getBlockState(buttonPos).is(Blocks.POLISHED_BLACKSTONE_BUTTON)
                            ? buttonPos
                            : buttonPos.below();
            client.gameMode.useItemOn(
                    player,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(target, Direction.UP, padPos, false));
        }
        if (subTicks > 55) {
            throw new IllegalStateException(
                    "Did not observe EXTRACT_LIFT_CHARGING in RaidHudState (state="
                            + snap.extractState()
                            + ", dist="
                            + (player == null
                                    ? "?"
                                    : String.format(
                                            Locale.ROOT,
                                            "%.2f",
                                            Math.hypot(
                                                    player.getX() - (floor1Lift.x() + 0.5),
                                                    player.getZ() - (floor1Lift.z() + 0.5))))
                            + ")");
        }
    }

    private void tickWaitFloor2(Minecraft client) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        if (player != null && player.getX() >= parsedMap.floorSepX() - 16 && snap.floorIndex() >= 1) {
            CellInfo elev2 =
                    parsedMap.cells().values().stream()
                            .filter(c -> c.floor() == 1 && "ELEVATOR".equals(c.type()))
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException("No 2F ELEVATOR cell in /raid map"));
            CellInfo bossCell =
                    parsedMap.cells().values().stream()
                            .filter(c -> c.floor() == 1 && "BOSS_ARENA".equals(c.type()))
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException("No 2F BOSS_ARENA cell in /raid map"));
            this.bossCenter = cellCenterVec(parsedMap, bossCell);
            List<CellInfo> path = bfsPath(parsedMap, 1, elev2, bossCell);
            buildWaypointsForPath(parsedMap, path, true);
            subTicks = 0;
            stallTicks = 0;
            lastProgressX = player.getX();
            lastProgressZ = player.getZ();
            phase = Phase.WALK_TO_BOSS_ARENA;
            return;
        }
        subTicks++;
        if (subTicks > 90) {
            throw new IllegalStateException(
                    "Timed out waiting for lift teleport to Floor 2 (x="
                            + (player == null ? "?" : player.getX())
                            + ", floorIndex="
                            + snap.floorIndex()
                            + ")");
        }
    }

    private void tickWalkToBossArena(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        double distToBossCenter = Math.hypot(player.getX() - bossCenter.x, player.getZ() - bossCenter.z);
        boolean insideBossRoom = snap.currentRoomName().contains("ボスアリーナ") && distToBossCenter <= 7.5;
        LivingEntity boss = findBossEntity(client, player);
        double distToBoss =
                boss != null
                        ? Math.hypot(player.getX() - boss.getX(), player.getZ() - boss.getZ())
                        : distToBossCenter;
        boolean hasLos = boss != null && player.hasLineOfSight(boss);
        if (insideBossRoom && boss != null && distToBoss >= 2.6 && distToBoss <= 10.5 && hasLos) {
            releaseMovement(client);
            subTicks = 0;
            bossAimTicks = 0;
            phase = Phase.BOSS_ARENA_AIM;
            return;
        }
        if (insideBossRoom && boss != null) {
            aimAt(player, new Vec3(boss.getX(), boss.getY() + boss.getBbHeight() * 0.55, boss.getZ()));
            client.options.keySprint.setDown(false);
            client.options.keyJump.setDown(false);
            if (!hasLos) {
                boolean strafeRight = (subTicks / 14) % 2 == 0;
                client.options.keyRight.setDown(strafeRight);
                client.options.keyLeft.setDown(!strafeRight);
                client.options.keyUp.setDown(distToBoss > 5.5);
                client.options.keyDown.setDown(distToBoss < 2.6);
            } else if (distToBoss < 2.6) {
                client.options.keyRight.setDown(false);
                client.options.keyLeft.setDown(false);
                client.options.keyUp.setDown(false);
                client.options.keyDown.setDown(true);
            } else {
                client.options.keyRight.setDown(false);
                client.options.keyLeft.setDown(false);
                client.options.keyUp.setDown(true);
                client.options.keyDown.setDown(false);
            }
            subTicks++;
            if (subTicks > 700) {
                throw new IllegalStateException(
                        String.format(
                                Locale.ROOT,
                                "Timed out framing 2F BOSS_ARENA (pos=%.1f,%.1f room=%s bossDist=%.1f los=%s)",
                                player.getX(),
                                player.getZ(),
                                snap.currentRoomName(),
                                distToBoss,
                                hasLos));
            }
            return;
        }
        boolean reachedAll = stepAlongWaypoints(client, player, 1.25, false);
        if (reachedAll && insideBossRoom && boss != null && hasLos) {
            releaseMovement(client);
            subTicks = 0;
            bossAimTicks = 0;
            phase = Phase.BOSS_ARENA_AIM;
            return;
        }
        subTicks++;
        if (subTicks > 700) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "Timed out walking to 2F BOSS_ARENA (pos=%.1f,%.1f dist=%.1f wp=%d/%d)",
                            player.getX(),
                            player.getZ(),
                            distToBossCenter,
                            waypointIndex,
                            waypoints.size()));
        }
    }

    private void tickBossArenaAim(Minecraft client) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        LivingEntity boss = findBossEntity(client, player);
        if (player == null || !snap.active() || !snap.bossActive() || boss == null) {
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException(
                        "Boss arena HUD/entity not ready during aim (active="
                                + snap.active()
                                + ", bossActive="
                                + snap.bossActive()
                                + ", bossEntity="
                                + (boss != null)
                                + ")");
            }
            return;
        }
        releaseMovement(client);
        if (!player.hasLineOfSight(boss)) {
            client.options.keyRight.setDown(true);
            bossAimTicks = 0;
        } else {
            bossAimTicks++;
        }
        aimAt(player, new Vec3(boss.getX(), boss.getY() + boss.getBbHeight() * 0.65, boss.getZ()));
        if (bossAimTicks >= 6) {
            releaseMovement(client);
            bossAimTicks = 0;
            subTicks = 0;
            phase = Phase.BOSS_ARENA_SHOT;
        }
    }

    private void tickBossArenaShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        LivingEntity boss = findBossEntity(client, player);
        if (!snap.active() || !snap.bossActive() || boss == null) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Boss arena HUD/entity not ready (active="
                                + snap.active()
                                + ", bossActive="
                                + snap.bossActive()
                                + ", bossEntity="
                                + (boss != null)
                                + ")");
            }
            return;
        }
        aimAt(player, new Vec3(boss.getX(), boss.getY() + boss.getBbHeight() * 0.65, boss.getZ()));
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();
        Layout layout = RaidHudLayoutMath.compute(sw, sh, snap);
        if (layout.rightPanel().intersects(layout.topBanner())) {
            throw new IllegalStateException(
                    "RaidHudOverlay overlap detected between rightPanel="
                            + layout.rightPanel()
                            + " and topBanner="
                            + layout.topBanner());
        }
        zeroOverlapVerified = true;
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "05-raid-boss-arena-hud.png");
        recordPass(
                "raid_boss_arena_hud",
                "boss=" + snap.bossName() + " hp=" + Math.round(snap.bossHp()) + "/" + Math.round(snap.bossMaxHp()) + " zeroOverlap=true",
                now);
        sendCommand(client, "raid leave");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.LEAVE_RAID_WAIT;
    }

    private void tickLeaveRaidWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        boolean backInOverworld = player != null && Math.abs(player.getX() - ARENA_X) < 30.0;
        if (snap.active() || !backInOverworld) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "raid leave");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Did not return to overworld with inactive HUD after /raid leave (hudActive="
                                + snap.active()
                                + ", back="
                                + backInOverworld
                                + ")");
            }
            return;
        }
        recordPass("raid_hud_cleared_on_exit", "hudActive=false returned to overworld", now);
        sendCommand(client, "raid");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STATS_LOBBY_WAIT;
    }

    private void tickStatsLobbyWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド ロビー");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "raid");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("RaidLobbyGui did not reopen before stats step");
            }
            return;
        }
        Slot statsBtn = slotAtIndex(chest, 33);
        if (statsBtn == null || !statsBtn.hasItem()) {
            throw new IllegalStateException("Stats button missing at RaidLobbyGui slot 33");
        }
        clickSlot(client, chest, 33);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.STATS_OPEN_WAIT;
    }

    private void tickStatsOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド 戦績・ランキング");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                AbstractContainerScreen<?> lobby = requireOpenContainerWithTitle(client, "ふぐレイド ロビー");
                if (lobby != null) {
                    clickSlot(client, lobby, 33);
                }
            }
            if (subTicks > 55) {
                throw new IllegalStateException("RaidStatsGui did not open from slot 33");
            }
            return;
        }
        Slot personal = slotAtIndex(chest, 13);
        if (personal == null || !personal.hasItem()) {
            throw new IllegalStateException("RaidStatsGui slot 13 missing");
        }
        hoveredSlot = 13;
        hoverSlot(client, chest, personal);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STATS_SHOT;
    }

    private void tickStatsShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド 戦績・ランキング");
        if (chest == null) {
            throw new IllegalStateException("RaidStatsGui closed before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlot);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("RaidStatsGui slot 13 empty");
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-raid-stats-gui.png");
        recordPass("raid_stats_gui", "slot13=" + slot.getItem().getHoverName().getString(), now);
        closeCurrentScreen(client);
        sendCommand(client, "raid test items");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SHOWCASE_OPEN_WAIT;
    }

    private void tickShowcaseOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド アイテム図鑑");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "raid test items");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("RaidItemShowcaseGui did not open via /raid test items");
            }
            return;
        }
        // Move cursor to top-left corner so no tooltip blocks any of the 31 custom item icons
        moveCursorToGuiCorner(client, chest);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SHOWCASE_GALLERY_SHOT;
    }

    private void tickShowcaseGalleryShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド アイテム図鑑");
        if (chest == null) {
            throw new IllegalStateException("RaidItemShowcaseGui closed before gallery screenshot");
        }
        Slot singularity = slotAtIndex(chest, 41);
        Slot keySlot = slotAtIndex(chest, 52);
        if (singularity == null || !singularity.hasItem() || keySlot == null || !keySlot.hasItem()) {
            throw new IllegalStateException("RaidItemShowcaseGui missing expected slots 41/52");
        }
        moveCursorToGuiCorner(client, chest);
        clearVanillaToasts(client);
        captureScreenshot(client, "07-raid-items-gallery-31.png");
        recordPass(
                "raid_items_gallery_31",
                "slot41=" + singularity.getItem().getHoverName().getString() + " slot52=" + keySlot.getItem().getHoverName().getString(),
                now);
        hoveredSlot = 41;
        hoverSlot(client, chest, singularity);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SHOWCASE_HOVER_SHOT;
    }

    private void tickShowcaseHoverShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐレイド アイテム図鑑");
        if (chest == null) {
            throw new IllegalStateException("RaidItemShowcaseGui closed before hover screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlot);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("RaidItemShowcaseGui slot 41 empty");
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "08-raid-items-tooltip.png");
        recordPass("raid_items_tooltip", "slot41=" + slot.getItem().getHoverName().getString(), now);
        closeCurrentScreen(client);
        sendCommand(client, "clear " + user);
        sendCommand(client, "raid test items give");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.SHOWCASE_HAND_WAIT;
    }

    private void tickShowcaseHandWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gui.screen() != null) {
            return;
        }
        if (player.getInventory().getItem(4).isEmpty() || player.getInventory().getItem(5).isEmpty()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Showcase hotbar items did not arrive via /raid test items give");
            }
            return;
        }
        player.getInventory().setSelectedSlot(4);
        player.setXRot(0.0f);
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 35;
        phase = Phase.SHOWCASE_HAND_SINGULARITY_SHOT;
    }

    private void tickShowcaseHandSingularityShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            throw new IllegalStateException("Player missing for held-item shot");
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "09-raid-items-hand-singularity.png");
        recordPass(
                "raid_items_hand_singularity",
                "held=" + player.getInventory().getItem(4).getHoverName().getString(),
                now);
        player.getInventory().setSelectedSlot(5);
        subTicks = 0;
        tickWait = 35;
        phase = Phase.SHOWCASE_HAND_MEDKIT_SHOT;
    }

    private void tickShowcaseHandMedkitShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            throw new IllegalStateException("Player missing for medkit held-item shot");
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "10-raid-items-hand-medkit.png");
        recordPass(
                "raid_items_hand_medkit",
                "held=" + player.getInventory().getItem(5).getHoverName().getString(),
                now);
        sendCommand(client, "clear " + user);
        sendCommand(client, "raid end");
        sendCommand(client, "raid resetcd " + user);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        player.getInventory().setSelectedSlot(0);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "raid ended, cooldown reset, hotbar.0 restored", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private boolean stepAlongWaypoints(
            Minecraft client, LocalPlayer player, double arriveThreshold, boolean stopBeforeLast) {
        if (waypointIndex >= waypoints.size()) {
            return true;
        }
        Vec3 wp = waypoints.get(waypointIndex);
        double dx = wp.x - player.getX();
        double dz = wp.z - player.getZ();
        double horizDist = Math.hypot(dx, dz);
        double threshold = (stopBeforeLast && waypointIndex == waypoints.size() - 1) ? 1.85 : arriveThreshold;
        if (horizDist <= threshold) {
            waypointIndex++;
            stallTicks = 0;
            if (waypointIndex >= waypoints.size()) {
                return true;
            }
            wp = waypoints.get(waypointIndex);
            dx = wp.x - player.getX();
            dz = wp.z - player.getZ();
        }
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(0.0f);
        client.options.keyUp.setDown(true);
        client.options.keySprint.setDown(true);

        double moved = Math.hypot(player.getX() - lastProgressX, player.getZ() - lastProgressZ);
        if (moved < 0.08) {
            stallTicks++;
            if (stallTicks >= 10) {
                clearBlockingMob(client, player);
                client.options.keyJump.setDown(stallTicks % 4 < 2);
            }
        } else {
            stallTicks = 0;
            client.options.keyJump.setDown(false);
            lastProgressX = player.getX();
            lastProgressZ = player.getZ();
        }
        return false;
    }

    private static void clearBlockingMob(Minecraft client, LocalPlayer player) {
        if (client.level == null || client.gameMode == null) {
            return;
        }
        List<LivingEntity> mobs =
                client.level.getEntitiesOfClass(
                        LivingEntity.class,
                        player.getBoundingBox().inflate(3.5),
                        e -> !e.isRemoved() && e != player && !(e instanceof Player) && !(e instanceof ArmorStand));
        LivingEntity nearest =
                mobs.stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
        if (nearest != null && player.getAttackStrengthScale(0.0f) >= 0.75f) {
            client.gameMode.attack(player, nearest);
        }
    }

    private static void releaseMovement(Minecraft client) {
        if (client != null && client.options != null) {
            client.options.keyUp.setDown(false);
            client.options.keyDown.setDown(false);
            client.options.keyLeft.setDown(false);
            client.options.keyRight.setDown(false);
            client.options.keySprint.setDown(false);
            client.options.keyJump.setDown(false);
        }
    }

    private void buildWaypointsForPath(ParsedRaidMap map, List<CellInfo> path, boolean stopAtCenter) {
        waypoints.clear();
        waypointIndex = 0;
        for (int i = 1; i < path.size(); i++) {
            Vec3 prev = cellCenterVec(map, path.get(i - 1));
            Vec3 c = cellCenterVec(map, path.get(i));
            // Doorway center waypoint keeps bot aligned to 3-block-wide room openings
            waypoints.add(new Vec3((prev.x + c.x) * 0.5, 65.0, (prev.z + c.z) * 0.5));
            if (i == path.size() - 1 && !stopAtCenter) {
                // Approach lift pad up to 1.6 blocks away
                waypoints.add(new Vec3(floor1Lift.x() + 0.5, 65.0, floor1Lift.z() + 0.5));
            } else {
                waypoints.add(c);
            }
        }
    }

    private static Vec3 cellCenterVec(ParsedRaidMap map, CellInfo cell) {
        int mid = map.stride() / 2;
        double cx = cell.floor() * (double) map.floorSepX() + cell.x() * (double) map.stride() + mid + 0.5;
        double cz = cell.z() * (double) map.stride() + mid + 0.5;
        return new Vec3(cx, 65.0, cz);
    }

    private static List<CellInfo> bfsPath(
            ParsedRaidMap map, int floor, CellInfo start, CellInfo goal) {
        ArrayDeque<CellInfo> q = new ArrayDeque<>();
        Map<String, CellInfo> parent = new HashMap<>();
        Set<String> visited = new HashSet<>();
        q.add(start);
        visited.add(start.key());
        while (!q.isEmpty()) {
            CellInfo cur = q.poll();
            if (cur.key().equals(goal.key())) {
                List<CellInfo> path = new ArrayList<>();
                CellInfo step = cur;
                while (step != null) {
                    path.add(step);
                    step = parent.get(step.key());
                }
                Collections.reverse(path);
                return path;
            }
            for (String dir : cur.links()) {
                int nx = cur.x();
                int nz = cur.z();
                switch (dir) {
                    case "N" -> nz -= 1;
                    case "S" -> nz += 1;
                    case "W" -> nx -= 1;
                    case "E" -> nx += 1;
                    default -> {}
                }
                CellInfo next = map.cells().get(floor + ":" + nx + "," + nz);
                if (next != null && visited.add(next.key())) {
                    parent.put(next.key(), cur);
                    q.add(next);
                }
            }
        }
        throw new IllegalStateException(
                "No BFS path on floor " + floor + " from " + start.key() + " to " + goal.key());
    }

    private static ParsedRaidMap tryParseMapFromChat(Minecraft client) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return null;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (!(chat instanceof ChatMessagesAccessor accessor)) {
            return null;
        }
        List<String> lines = new ArrayList<>();
        for (GuiMessage msg : accessor.fugu$allMessages()) {
            if (msg != null && msg.content() != null) {
                lines.add(msg.content().getString().replaceAll("§.", "").trim());
            }
        }
        String header = null;
        boolean hasExtract = false;
        for (String line : lines) {
            if (line.contains("floorSepX=") && line.contains("sizeRange=")) {
                header = line;
            }
            if (line.contains("extract=")) {
                hasExtract = true;
            }
        }
        if (header == null || !hasExtract) {
            return null;
        }
        int floors = parseIntField(header, "floors", 2);
        int floorSepX = parseIntField(header, "floorSepX", 256);
        int stride = 25;
        Matcher sizeM = Pattern.compile("sizeRange=\\d+-(\\d+)").matcher(header);
        if (sizeM.find()) {
            stride = Integer.parseInt(sizeM.group(1));
        }
        Map<String, CellInfo> cells = new HashMap<>();
        List<ElevatorInfo> elevators = new ArrayList<>();
        Pattern cellP = Pattern.compile("floor=(\\d+)\\s+cell=(\\d+),(\\d+)\\s+type=([^\\s]+).*?links=([^\\s]*)");
        Pattern elevP = Pattern.compile("elevator=(-?\\d+),(-?\\d+),(-?\\d+)\\s+floor=(\\d+)\\s+up=(true|false)\\s+down=(true|false)");
        for (String line : lines) {
            Matcher cm = cellP.matcher(line);
            if (cm.find()) {
                int f = Integer.parseInt(cm.group(1));
                int cx = Integer.parseInt(cm.group(2));
                int cz = Integer.parseInt(cm.group(3));
                String type = cm.group(4);
                Set<String> links = new HashSet<>();
                for (String token : cm.group(5).split(",")) {
                    if (!token.isBlank()) {
                        links.add(token.trim());
                    }
                }
                CellInfo info = new CellInfo(f, cx, cz, type, links);
                cells.put(info.key(), info);
                continue;
            }
            Matcher em = elevP.matcher(line);
            if (em.find()) {
                elevators.add(
                        new ElevatorInfo(
                                Integer.parseInt(em.group(4)),
                                Integer.parseInt(em.group(1)),
                                Integer.parseInt(em.group(2)),
                                Integer.parseInt(em.group(3)),
                                Boolean.parseBoolean(em.group(5)),
                                Boolean.parseBoolean(em.group(6))));
            }
        }
        if (cells.isEmpty() || elevators.isEmpty()) {
            return null;
        }
        return new ParsedRaidMap(floors, floorSepX, stride, cells, elevators);
    }

    private static int parseIntField(String line, String key, int fallback) {
        Matcher m = Pattern.compile(key + "=(\\d+)").matcher(line);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    private LivingEntity findBossEntity(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return null;
        }
        List<LivingEntity> candidates =
                client.level.getEntitiesOfClass(
                        LivingEntity.class,
                        player.getBoundingBox().inflate(24.0),
                        e -> {
                            if (e.isRemoved() || e == player || e instanceof Player || e instanceof ArmorStand) {
                                return false;
                            }
                            Component name = e.getCustomName();
                            if (name != null && name.getString().contains("アイアン・ウォーデン")) {
                                return true;
                            }
                            if (String.valueOf(e.getType()).toLowerCase(Locale.ROOT).contains("piglin_brute") && bossCenter != null) {
                                double d = Math.hypot(e.getX() - bossCenter.x, e.getZ() - bossCenter.z);
                                return d <= 16.0;
                            }
                            return false;
                        });
        return candidates.stream()
                .min(Comparator.comparingDouble(player::distanceToSqr))
                .orElse(null);
    }

    private static AbstractContainerScreen<?> requireOpenContainerWithTitle(
            Minecraft client, String titleFragment) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)) {
            return null;
        }
        return chest.getTitle().getString().contains(titleFragment) ? chest : null;
    }

    private static Slot slotAtIndex(AbstractContainerScreen<?> chest, int index) {
        if (chest == null || index < 0 || index >= chest.getMenu().slots.size()) {
            return null;
        }
        return chest.getMenu().slots.get(index);
    }

    private static void clickSlot(Minecraft client, AbstractContainerScreen<?> chest, int slotIndex) {
        if (client.gameMode == null || client.player == null) {
            throw new IllegalStateException("Cannot click container slot without gameMode/player");
        }
        client.gameMode.handleContainerInput(
                chest.getMenu().containerId, slotIndex, 0, ContainerInput.PICKUP, client.player);
    }

    private static void hoverSlot(
            Minecraft client, AbstractContainerScreen<?> screen, Slot slot) {
        if (!(screen instanceof AbstractContainerScreenAccessor accessor) || slot == null) {
            return;
        }
        int guiX = accessor.fugu$leftPos() + slot.x + 8;
        int guiY = accessor.fugu$topPos() + slot.y + 8;
        double targetGuiX = guiX + 0.25;
        double targetGuiY = guiY + 0.25;
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = targetGuiX * window.getScreenWidth() / scaledW;
            double rawY = targetGuiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
                // Best-effort
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(targetGuiX, targetGuiY);
        } catch (Throwable ignored) {
            // Best-effort
        }
    }

    private static void updateMouseHandlerPos(
            MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        initMouseReflection();
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {
                // Fall back
            }
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
                // Best-effort
            }
        }
    }

    private static void initMouseReflection() {
        if (mouseReflectionInit) {
            return;
        }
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
                // fall through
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
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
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
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null) {
            return;
        }
        releaseMovement(client);
        if (client.getConnection() == null) {
            return;
        }
        try {
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            client.getConnection().sendCommand("raid leave");
            client.getConnection().sendCommand("raid end");
            client.getConnection().sendCommand("raid resetcd " + user);
        } catch (Throwable ignored) {
            // best-effort cleanup
        }
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        releaseMovement(client);
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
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

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(2048);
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
        sb.append("    \"zeroOverlapVerified\": ").append(zeroOverlapVerified).append(",\n");
        sb.append("    \"screenshotsCount\": ").append(screenshots.size()).append("\n");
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

    private static boolean hasActiveOverlay(Minecraft client) {
        if (client == null) {
            return false;
        }
        try {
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

    private static void moveCursorToGuiCorner(Minecraft client, Screen screen) {
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = 4.0 * window.getScreenWidth() / scaledW;
            double rawY = 4.0 * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(4.0, 4.0);
        } catch (Throwable ignored) {
        }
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
            tickWait = Math.max(tickWait, 130);
            return true;
        }
        return false;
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
