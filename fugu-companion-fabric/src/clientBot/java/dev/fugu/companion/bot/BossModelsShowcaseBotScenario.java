package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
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
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated B-190/B-197 real-client OpenGL verification scenario for Hunt & Raid BetterModel bosses + Red Ground AoE telegraphs. */
public final class BossModelsShowcaseBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 290_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final int EXPECTED_SCREENSHOTS = 11;
    private static final int PRE_SHOT_CLEAN_TICKS = 3;
    private static final int COLOSSEUM_CHUNK_SETTLE_TICKS = 30;
    private static final int RED_AOE_MIN_DISPLAYS = 4;
    private static final double RED_AOE_SCAN_RADIUS = 24.0;
    private static final int HUNT_AOE_HOLD_TICKS = 4;
    private static final int HUNT_AOE_SOFT_FALLBACK_TICKS = 210;
    private static final int HUNT_AOE_HARD_TIMEOUT_TICKS = 240;
    private static final int RAID_TIER1_AOE_HOLD_TICKS = 10;
    private static final int RAID_TIER4_AOE_HOLD_TICKS = 4;
    private static final int RAID_AOE_SOFT_FALLBACK_TICKS = 250;
    private static final int RAID_AOE_HARD_TIMEOUT_TICKS = 280;
    private static final Vec3 COLOSSEUM_VANTAGE = new Vec3(0.5, 85.0, -23.5);
    private static final Vec3 COLOSSEUM_TARGET = new Vec3(0.5, 64.5, -0.5);

    private enum Phase {
        JOIN_AND_PREPARE,
        COLOSSEUM_ARRIVE_WAIT,
        COLOSSEUM_OVERVIEW_SHOT,
        HUNT_LOBBY_PREP,
        HUNT_LOBBY_OPEN_WAIT,
        HUNT_LOBBY_SHOT,
        HUNT_LOBBY_TOOLTIP_SHOT,
        HUNT_IGNIS_WAIT,
        HUNT_IGNIS_SHOT,
        HUNT_IGNIS_AOE_WAIT,
        HUNT_IGNIS_AOE_SHOT,
        HUNT_GLACIES_WAIT,
        HUNT_GLACIES_SHOT,
        HUNT_GLACIES_AOE_WAIT,
        HUNT_GLACIES_AOE_SHOT,
        HUNT_LEAVE_WAIT,
        RAID_PREP_AND_START,
        RAID_ENTER_WAIT,
        RAID_MAP_PARSE_WAIT,
        RAID_WALK_TO_LIFT,
        RAID_LIFT_CLICK,
        RAID_WAIT_NEXT_FLOOR,
        RAID_WALK_TO_BOSS,
        RAID_BOSS_AIM_WAIT,
        RAID_BOSS_SHOT,
        RAID_BOSS_AOE_WAIT,
        RAID_BOSS_AOE_SHOT,
        RAID_LEAVE_WAIT,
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
    private record ParsedFloorMap(
            int floors, int floorSepX, int stride, Map<String, CellInfo> cells, List<ElevatorInfo> elevators) {}
    private record WideLosResult(boolean centerClear, boolean leftBlocked, boolean rightBlocked) {
        boolean allClear() {
            return centerClear && !leftBlocked && !rightBlocked;
        }
    }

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
    private int colosseumChunkWaitTicks;
    private int colosseumChunkSettleTicks;
    private boolean huntBossPositioned;
    private int huntBossRepositionAttempts;
    private boolean raidStartCmdSent;
    private int raidTargetTier = 1;
    private long raidSeed = 12345L;
    private String raidBossNameNeedle = "アイアン・ウォーデン";
    private String raidBossTypeNeedle = "piglin_brute";
    private String raidShotFile = "05-raid-boss-tier1-iron-warden.png";
    private String raidStepName = "raid_boss_tier1_iron_warden";
    private String raidAoeShotFile = "05b-raid-warden-red-aoe.png";
    private String raidAoeStepName = "raid_warden_red_aoe";
    private int raidCurrentFloor;
    private ParsedFloorMap floorMap;
    private ElevatorInfo currentLift;
    private Vec3 bossCenter;
    private final List<Vec3> waypoints = new ArrayList<>();
    private int waypointIndex;
    private double lastProgressX;
    private double lastProgressZ;
    private int stallTicks;
    private int bossAimTicks;
    private int bossGoodAimTicks;
    private int raidBackupStallTicks;
    private int aoeWaitTicks;
    private boolean aoeDetected;
    private int aoeHoldTicks;
    private int aoeMaxRedCount;

    public BossModelsShowcaseBotScenario(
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
                throw new IllegalStateException("Hard timeout (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get() || dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"boss-models".equals(scenario)) {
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
        if (!finished) {
            failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
        }
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case COLOSSEUM_ARRIVE_WAIT -> tickColosseumArriveWait(client);
            case COLOSSEUM_OVERVIEW_SHOT -> tickColosseumOverviewShot(client, now);
            case HUNT_LOBBY_PREP -> tickHuntLobbyPrep(client);
            case HUNT_LOBBY_OPEN_WAIT -> tickHuntLobbyOpenWait(client);
            case HUNT_LOBBY_SHOT -> tickHuntLobbyShot(client, now);
            case HUNT_LOBBY_TOOLTIP_SHOT -> tickHuntLobbyTooltipShot(client, now);
            case HUNT_IGNIS_WAIT -> tickHuntBossWait(client, "イグニス", Phase.HUNT_IGNIS_SHOT);
            case HUNT_IGNIS_SHOT -> tickHuntIgnisShot(client, now);
            case HUNT_IGNIS_AOE_WAIT -> tickHuntBossAoeWait(client, "イグニス", Phase.HUNT_IGNIS_AOE_SHOT);
            case HUNT_IGNIS_AOE_SHOT -> tickHuntIgnisAoeShot(client, now);
            case HUNT_GLACIES_WAIT -> tickHuntBossWait(client, "グラキエス", Phase.HUNT_GLACIES_SHOT);
            case HUNT_GLACIES_SHOT -> tickHuntGlaciesShot(client, now);
            case HUNT_GLACIES_AOE_WAIT -> tickHuntBossAoeWait(client, "グラキエス", Phase.HUNT_GLACIES_AOE_SHOT);
            case HUNT_GLACIES_AOE_SHOT -> tickHuntGlaciesAoeShot(client, now);
            case HUNT_LEAVE_WAIT -> tickHuntLeaveWait(client);
            case RAID_PREP_AND_START -> tickRaidPrepAndStart(client);
            case RAID_ENTER_WAIT -> tickRaidEnterWait(client);
            case RAID_MAP_PARSE_WAIT -> tickRaidMapParseWait(client);
            case RAID_WALK_TO_LIFT -> tickRaidWalkToLift(client);
            case RAID_LIFT_CLICK -> tickRaidLiftClick(client);
            case RAID_WAIT_NEXT_FLOOR -> tickRaidWaitNextFloor(client);
            case RAID_WALK_TO_BOSS -> tickRaidWalkToBoss(client);
            case RAID_BOSS_AIM_WAIT -> tickRaidBossAimWait(client);
            case RAID_BOSS_SHOT -> tickRaidBossShot(client, now);
            case RAID_BOSS_AOE_WAIT -> tickRaidBossAoeWait(client);
            case RAID_BOSS_AOE_SHOT -> tickRaidBossAoeShot(client, now);
            case RAID_LEAVE_WAIT -> tickRaidLeaveWait(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        clearUpdateNotice();
        boolean arenaReady = Math.abs(player.getX() - ARENA_X) < 15.0 && Math.abs(player.getZ() - ARENA_Z) < 15.0;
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
            if (++subTicks > 40) {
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
        if (!prepSent) {
            // Send asyncreward early so balance popup & actionbar sync settle before Shot 01.
            sendCommand(client, "fugu asyncreward 100000");
            sendCommand(client, "raid end");
            sendCommand(client, "raid resetcd " + user);
            sendCommand(client, "hunt stop");
            sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
            sendCommand(client, "hunt arena colosseum");
            sendCommand(client, "hunt join");
            prepSent = true;
            subTicks = 0;
            tickWait = 16;
            phase = Phase.COLOSSEUM_ARRIVE_WAIT;
        }
    }

    private void tickColosseumArriveWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        boolean inColosseum = Math.abs(player.getX()) < 35.0 && Math.abs(player.getZ()) < 35.0;
        if (!inColosseum) {
            if (++subTicks == 25) {
                sendCommand(client, "hunt join");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Did not arrive in Hunt Colosseum (pos=" + player.getX() + "," + player.getZ() + ")");
            }
            return;
        }
        sendCommand(client, "gamemode creative " + user);
        sendCommand(client, colosseumTpCommand());
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.getInventory().setSelectedSlot(8);
        colosseumChunkWaitTicks = 0;
        colosseumChunkSettleTicks = 0;
        subTicks = 0;
        tickWait = 10;
        phase = Phase.COLOSSEUM_OVERVIEW_SHOT;
    }

    private void tickColosseumOverviewShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.setDeltaMovement(Vec3.ZERO);
        aimAt(player, COLOSSEUM_TARGET);
        if (subTicks == 0) {
            sendCommand(client, colosseumTpCommand());
            subTicks = 1;
            colosseumChunkWaitTicks = 0;
            colosseumChunkSettleTicks = 0;
            tickWait = 6;
            return;
        }
        if (subTicks == 1) {
            if (!allColosseumChunksLoaded(client)) {
                if (++colosseumChunkWaitTicks > 200) {
                    throw new IllegalStateException("Timed out waiting for Colosseum chunks cx=-2..2 cz=-2..2");
                }
                return;
            }
            if (++colosseumChunkSettleTicks < COLOSSEUM_CHUNK_SETTLE_TICKS) {
                return;
            }
            subTicks = 2;
            clearHudForShot(client, true, true);
            return;
        }
        if (subTicks < 2 + PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, true, true);
            subTicks++;
            return;
        }
        aimAt(player, COLOSSEUM_TARGET);
        captureScreenshot(client, "01-hunt-colosseum-overview.png");
        recordPass(
                "hunt_colosseum_overview",
                String.format(
                        Locale.ROOT,
                        "vantage=(%.1f,%.1f,%.1f) target=(%.1f,%.1f,%.1f) chunks=5x5+%dt",
                        COLOSSEUM_VANTAGE.x,
                        COLOSSEUM_VANTAGE.y,
                        COLOSSEUM_VANTAGE.z,
                        COLOSSEUM_TARGET.x,
                        COLOSSEUM_TARGET.y,
                        COLOSSEUM_TARGET.z,
                        COLOSSEUM_CHUNK_SETTLE_TICKS),
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.HUNT_LOBBY_PREP;
    }

    private void tickHuntLobbyPrep(Minecraft client) {
        if (subTicks == 0) {
            sendCommand(client, "gamemode survival " + user);
            sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
            sendCommand(client, "tp " + user + " 0.5 64.0 14.5 180 0");
            if (client.player != null) {
                client.player.getInventory().setSelectedSlot(0);
            }
            subTicks = 1;
            tickWait = 8;
            return;
        }
        clearHudForShot(client, true, true);
        sendCommand(client, "hunt");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.HUNT_LOBBY_OPEN_WAIT;
    }

    private void tickHuntLobbyOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "協力ハント ロビー");
        if (chest == null) {
            if (++subTicks == 20) {
                sendCommand(client, "hunt");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("/hunt lobby GUI did not open");
            }
            return;
        }
        for (int idx : new int[] {19, 21, 23, 25}) {
            Slot s = slotAtIndex(chest, idx);
            if (s == null || !s.hasItem()) {
                throw new IllegalStateException("HuntGui missing boss slot " + idx);
            }
        }
        Slot ignisSlot = slotAtIndex(chest, 23);
        String ignisName = ignisSlot.getItem().getHoverName().getString();
        if (!ignisName.contains("イグニス")) {
            throw new IllegalStateException("Expected Ignis Rex at slot 23, got: " + ignisName);
        }
        parkCursorCorner(client, chest, 8.0, 8.0);
        clearHudForShot(client, true, false);
        subTicks = 0;
        phase = Phase.HUNT_LOBBY_SHOT;
    }

    private void tickHuntLobbyShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "協力ハント ロビー");
        if (chest == null) {
            throw new IllegalStateException("HuntGui closed before unoccluded screenshot");
        }
        parkCursorCorner(client, chest, 8.0, 8.0);
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, true, false);
            subTicks++;
            return;
        }
        captureScreenshot(client, "02-hunt-lobby-gui-4bosses.png");
        recordPass("hunt_lobby_gui_4bosses", "unoccluded 4 boss slots (19/21/23/25) + footer", now);
        Slot ignisSlot = slotAtIndex(chest, 23);
        if (ignisSlot == null || !ignisSlot.hasItem()) {
            throw new IllegalStateException("HuntGui slot 23 empty before tooltip screenshot");
        }
        hoverSlot(client, chest, ignisSlot);
        clearHudForShot(client, true, false);
        subTicks = 0;
        phase = Phase.HUNT_LOBBY_TOOLTIP_SHOT;
    }

    private void tickHuntLobbyTooltipShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "協力ハント ロビー");
        if (chest == null) {
            throw new IllegalStateException("HuntGui closed before tooltip screenshot");
        }
        Slot ignisSlot = slotAtIndex(chest, 23);
        if (ignisSlot == null || !ignisSlot.hasItem()) {
            throw new IllegalStateException("HuntGui slot 23 empty before tooltip screenshot");
        }
        hoverSlot(client, chest, ignisSlot);
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, true, false);
            subTicks++;
            return;
        }
        captureScreenshot(client, "02b-hunt-lobby-gui-ignis-tooltip.png");
        recordPass("hunt_lobby_gui_ignis_tooltip", "slot23=" + ignisSlot.getItem().getHoverName().getString(), now);
        closeCurrentScreen(client);
        prepareHuntCombatLoadout(client);
        sendCommand(client, "tp " + user + " 0.5 64.0 12.5 facing 0.5 66.0 0.5");
        sendCommand(client, "hunt start ignis_rex");
        huntBossPositioned = false;
        huntBossRepositionAttempts = 0;
        subTicks = 0;
        tickWait = 10;
        phase = Phase.HUNT_IGNIS_WAIT;
    }

    private void tickHuntBossWait(Minecraft client, String bossNeedle, Phase shotPhase) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        player.getInventory().setSelectedSlot(0);
        if (shotPhase == Phase.HUNT_GLACIES_SHOT && subTicks == 0) {
            prepareHuntCombatLoadout(client);
            sendCommand(client, "tp " + user + " 0.5 64.0 12.5 facing 0.5 66.0 0.5");
            sendCommand(client, "hunt start glacies_mech");
            huntBossPositioned = false;
            huntBossRepositionAttempts = 0;
            subTicks = 1;
            tickWait = 10;
            return;
        }
        LivingEntity boss = findHuntBoss(client, player, bossNeedle);
        if (boss != null) {
            aimAt(player, bossTargetPoint(boss));
        }
        subTicks++;
        // Capture right after BetterModel attach + hide reapply (~1.4s), BEFORE t=4.0s particle burst attacks blind the camera
        if (subTicks >= 24 && boss != null) {
            if (!huntBossPositioned) {
                positionForHuntBossShot(client, player, boss);
                huntBossPositioned = true;
                huntBossRepositionAttempts = 1;
                tickWait = 5;
                return;
            }
            double horizDist = Math.hypot(player.getX() - boss.getX(), player.getZ() - boss.getZ());
            if ((!player.hasLineOfSight(boss) || horizDist < 8.5) && huntBossRepositionAttempts < 3) {
                positionForHuntBossShot(client, player, boss);
                huntBossRepositionAttempts++;
                tickWait = 5;
                return;
            }
            subTicks = 0;
            phase = shotPhase;
            return;
        }
        if (subTicks > 220) {
            throw new IllegalStateException("Timed out waiting for Hunt boss: " + bossNeedle);
        }
    }

    private void tickHuntIgnisShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        LivingEntity boss = findHuntBoss(client, player, "イグニス");
        if (player == null || boss == null) {
            throw new IllegalStateException("Ignis Rex entity missing at screenshot time");
        }
        aimAt(player, bossTargetPoint(boss));
        player.getInventory().setSelectedSlot(0);
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, false, true);
            subTicks++;
            return;
        }
        captureScreenshot(client, "03-hunt-boss-ignis-rex-action.png");
        recordPass(
                "hunt_boss_ignis_rex",
                String.format(Locale.ROOT, "dist=%.1f", player.distanceTo(boss)),
                now);
        resetAoeWaitState();
        subTicks = 0;
        tickWait = 0;
        phase = Phase.HUNT_IGNIS_AOE_WAIT;
    }

    private void tickHuntBossAoeWait(Minecraft client, String bossNeedle, Phase shotPhase) {
        LocalPlayer player = client.player;
        LivingEntity boss = findHuntBoss(client, player, bossNeedle);
        if (player == null || boss == null) {
            if (++subTicks > 60) {
                throw new IllegalStateException("Hunt boss missing while waiting for red AoE: " + bossNeedle);
            }
            return;
        }
        subTicks = 0;
        player.getInventory().setSelectedSlot(0);
        if (player.getHealth() < player.getMaxHealth() && aoeWaitTicks % 20 == 0) {
            sendCommand(client, "effect give " + user + " minecraft:instant_health 1 4 true");
        }
        int redCount = countRedAoeDisplays(client, boss, RED_AOE_SCAN_RADIUS);
        aoeMaxRedCount = Math.max(aoeMaxRedCount, redCount);
        int minRed = aoeWaitTicks >= HUNT_AOE_SOFT_FALLBACK_TICKS ? 1 : RED_AOE_MIN_DISPLAYS;
        Vec3 aim = huntBossAoeTargetPoint(boss);
        aimAt(player, aim);
        if (!aoeDetected) {
            if (redCount >= minRed) {
                aoeDetected = true;
                aoeHoldTicks = 0;
                positionAroundHuntBoss(client, player, boss, 12.5, 34.0, 9.0, aim);
                clearHudForShot(client, false, true);
                return;
            }
            double horizDist = Math.hypot(player.getX() - boss.getX(), player.getZ() - boss.getZ());
            if (aoeWaitTicks == 0 || ((horizDist > 10.5 || horizDist < 7.0) && aoeWaitTicks % 15 == 0)) {
                // Stay within non-blink aggro range (~9m) so the boss fires its Phase 1 telegraph promptly
                positionAroundHuntBoss(client, player, boss, 9.0, 28.0, 6.5, aim);
            }
            aoeWaitTicks++;
            if (aoeWaitTicks >= HUNT_AOE_HARD_TIMEOUT_TICKS) {
                throw new IllegalStateException(
                        "No active red ground AoE BlockDisplay entities appeared near Hunt boss "
                                + bossNeedle
                                + " within "
                                + aoeWaitTicks
                                + " ticks (maxRedDisplays="
                                + aoeMaxRedCount
                                + ")");
            }
            return;
        }
        aoeWaitTicks++;
        if (redCount == 0 || redCount < minRed) {
            aoeDetected = false;
            aoeHoldTicks = 0;
            if (aoeWaitTicks >= HUNT_AOE_HARD_TIMEOUT_TICKS) {
                throw new IllegalStateException(
                        "Red AoE displays disappeared before screenshot (redCount=" + redCount + ")");
            }
            return;
        }
        aoeHoldTicks++;
        if (aoeHoldTicks >= HUNT_AOE_HOLD_TICKS - PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, false, true);
        }
        if (aoeHoldTicks >= HUNT_AOE_HOLD_TICKS - 1) {
            subTicks = 0;
            phase = shotPhase;
        }
    }

    private void tickHuntIgnisAoeShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        LivingEntity boss = findHuntBoss(client, player, "イグニス");
        if (player == null || boss == null) {
            throw new IllegalStateException("Ignis Rex entity missing at red AoE screenshot time");
        }
        aimAt(player, huntBossAoeTargetPoint(boss));
        player.getInventory().setSelectedSlot(0);
        int redCount = countRedAoeDisplays(client, boss, RED_AOE_SCAN_RADIUS);
        aoeMaxRedCount = Math.max(aoeMaxRedCount, redCount);
        int minRed = aoeWaitTicks >= HUNT_AOE_SOFT_FALLBACK_TICKS ? 1 : RED_AOE_MIN_DISPLAYS;
        if (redCount == 0 || redCount < minRed) {
            aoeWaitTicks++;
            if (aoeWaitTicks < HUNT_AOE_HARD_TIMEOUT_TICKS) {
                aoeDetected = false;
                aoeHoldTicks = 0;
                subTicks = 0;
                phase = Phase.HUNT_IGNIS_AOE_WAIT;
                return;
            }
            throw new IllegalStateException(
                    "Red AoE displays disappeared before screenshot (redCount=" + redCount + ")");
        }
        clearHudForShot(client, false, true);
        captureScreenshot(client, "03b-hunt-ignis-red-aoe.png");
        recordPass(
                "hunt_ignis_red_aoe",
                String.format(
                        Locale.ROOT,
                        "redDisplays=%d maxRedDisplays=%d dist=%.1f waitTicks=%d",
                        redCount,
                        aoeMaxRedCount,
                        player.distanceTo(boss),
                        aoeWaitTicks),
                now);
        sendCommand(client, "hunt stop");
        huntBossPositioned = false;
        huntBossRepositionAttempts = 0;
        subTicks = 0;
        tickWait = 14;
        phase = Phase.HUNT_GLACIES_WAIT;
    }

    private void tickHuntGlaciesShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        LivingEntity boss = findHuntBoss(client, player, "グラキエス");
        if (player == null || boss == null) {
            throw new IllegalStateException("Glacies Mech entity missing at screenshot time");
        }
        aimAt(player, bossTargetPoint(boss));
        player.getInventory().setSelectedSlot(0);
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, false, true);
            subTicks++;
            return;
        }
        captureScreenshot(client, "04-hunt-boss-glacies-mech-action.png");
        recordPass(
                "hunt_boss_glacies_mech",
                String.format(Locale.ROOT, "dist=%.1f", player.distanceTo(boss)),
                now);
        resetAoeWaitState();
        subTicks = 0;
        tickWait = 0;
        phase = Phase.HUNT_GLACIES_AOE_WAIT;
    }

    private void tickHuntGlaciesAoeShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        LivingEntity boss = findHuntBoss(client, player, "グラキエス");
        if (player == null || boss == null) {
            throw new IllegalStateException("Glacies Mech entity missing at red AoE screenshot time");
        }
        aimAt(player, huntBossAoeTargetPoint(boss));
        player.getInventory().setSelectedSlot(0);
        int redCount = countRedAoeDisplays(client, boss, RED_AOE_SCAN_RADIUS);
        aoeMaxRedCount = Math.max(aoeMaxRedCount, redCount);
        int minRed = aoeWaitTicks >= HUNT_AOE_SOFT_FALLBACK_TICKS ? 1 : RED_AOE_MIN_DISPLAYS;
        if (redCount == 0 || redCount < minRed) {
            aoeWaitTicks++;
            if (aoeWaitTicks < HUNT_AOE_HARD_TIMEOUT_TICKS) {
                aoeDetected = false;
                aoeHoldTicks = 0;
                subTicks = 0;
                phase = Phase.HUNT_GLACIES_AOE_WAIT;
                return;
            }
            throw new IllegalStateException(
                    "Red AoE displays disappeared before screenshot (redCount=" + redCount + ")");
        }
        clearHudForShot(client, false, true);
        captureScreenshot(client, "04b-hunt-glacies-red-aoe.png");
        recordPass(
                "hunt_glacies_red_aoe",
                String.format(
                        Locale.ROOT,
                        "redDisplays=%d maxRedDisplays=%d dist=%.1f waitTicks=%d",
                        redCount,
                        aoeMaxRedCount,
                        player.distanceTo(boss),
                        aoeWaitTicks),
                now);
        sendCommand(client, "hunt stop");
        sendCommand(client, "hunt leave");
        subTicks = 0;
        tickWait = 10;
        phase = Phase.HUNT_LEAVE_WAIT;
    }

    private void tickHuntLeaveWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        boolean back = Math.abs(player.getX() - ARENA_X) < 40.0 && Math.abs(player.getZ() - ARENA_Z) < 40.0;
        if (!back) {
            if (++subTicks == 25) {
                sendCommand(client, "hunt leave");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Did not return from Colosseum after /hunt leave");
            }
            return;
        }
        raidStartCmdSent = false;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.RAID_PREP_AND_START;
    }

    private void tickRaidPrepAndStart(Minecraft client) {
        if (!raidStartCmdSent) {
            sendCommand(client, "raid end");
            sendCommand(client, "raid resetcd " + user);
            sendCommand(client, "effect clear " + user);
            sendCommand(client, "effect give " + user + " minecraft:resistance 300 4 true");
            sendCommand(client, "effect give " + user + " minecraft:regeneration 300 3 true");
            sendCommand(client, "effect give " + user + " minecraft:instant_health 1 4 true");
            sendCommand(client, "effect give " + user + " minecraft:speed 300 1 true");
            sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
            raidStartCmdSent = true;
            tickWait = 12;
            return;
        }
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(0);
        }
        clearHudForShot(client, false, false);
        sendCommand(client, "raid start tier" + raidTargetTier + " " + raidSeed);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.RAID_ENTER_WAIT;
    }

    private void tickRaidEnterWait(Minecraft client) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        boolean entered = player != null && Math.abs(player.getX() - ARENA_X) > 50.0;
        int expectedWireTier = Math.min(3, raidTargetTier);
        int expectedMinFloors = raidTargetTier >= 4 ? 4 : 2;
        if (!snap.active()
                || snap.tier() != expectedWireTier
                || snap.floorCount() < expectedMinFloors
                || snap.mapCells().isEmpty()
                || !entered) {
            if (++subTicks > 300) {
                throw new IllegalStateException(
                        "Timed out entering Raid tier"
                                + raidTargetTier
                                + " (active="
                                + snap.active()
                                + ", tier="
                                + snap.tier()
                                + ", floors="
                                + snap.floorCount()
                                + ")");
            }
            return;
        }
        raidCurrentFloor = 0;
        clearClientChat(client);
        sendCommand(client, "raid map 1");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.RAID_MAP_PARSE_WAIT;
    }

    private void tickRaidMapParseWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        ParsedFloorMap parsed = tryParseFloorMapFromChat(client, raidCurrentFloor);
        if (parsed == null) {
            if (++subTicks == 25) {
                clearClientChat(client);
                sendCommand(client, "raid map " + (raidCurrentFloor + 1));
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Failed to parse /raid map " + (raidCurrentFloor + 1));
            }
            return;
        }
        this.floorMap = parsed;
        CellInfo startCell = findNearestCellOnFloor(parsed, raidCurrentFloor, player.getX(), player.getZ());
        clearClientChat(client);
        subTicks = 0;
        stallTicks = 0;
        lastProgressX = player.getX();
        lastProgressZ = player.getZ();
        if (raidCurrentFloor < parsed.floors() - 1) {
            this.currentLift = parsed.elevators().stream()
                    .filter(e -> e.floor() == raidCurrentFloor && e.up())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No upward lift on floor " + raidCurrentFloor));
            CellInfo elevCell = findNearestCellOnFloor(parsed, raidCurrentFloor, currentLift.x() + 0.5, currentLift.z() + 0.5);
            buildWaypointsForPath(parsed, bfsPath(parsed, raidCurrentFloor, startCell, elevCell), false);
            phase = Phase.RAID_WALK_TO_LIFT;
        } else {
            CellInfo bossCell = parsed.cells().values().stream()
                    .filter(c -> c.floor() == raidCurrentFloor && "BOSS_ARENA".equals(c.type()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No BOSS_ARENA on top floor " + raidCurrentFloor));
            this.bossCenter = cellCenterVec(parsed, bossCell);
            buildWaypointsForPath(parsed, bfsPath(parsed, raidCurrentFloor, startCell, bossCell), true);
            phase = Phase.RAID_WALK_TO_BOSS;
        }
    }

    private void tickRaidWalkToLift(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        double distToPad = Math.hypot(player.getX() - (currentLift.x() + 0.5), player.getZ() - (currentLift.z() + 0.5));
        if (distToPad <= 2.2 || stepAlongWaypoints(client, player, 1.15, true)) {
            releaseMovement(client);
            subTicks = 0;
            tickWait = 24;
            phase = Phase.RAID_LIFT_CLICK;
            return;
        }
        if (++subTicks > 700) {
            throw new IllegalStateException("Timed out walking to lift on floor " + raidCurrentFloor);
        }
    }

    private void tickRaidLiftClick(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        releaseMovement(client);
        client.options.keyShift.setDown(false);
        double distToPad = Math.hypot(player.getX() - (currentLift.x() + 0.5), player.getZ() - (currentLift.z() + 0.5));
        if (distToPad > 2.3) {
            waypoints.clear();
            waypoints.add(new Vec3(currentLift.x() + 0.5, 65.0, currentLift.z() + 0.5));
            waypointIndex = 0;
            subTicks = 0;
            phase = Phase.RAID_WALK_TO_LIFT;
            return;
        }
        clickLiftPad(client, player, currentLift);
        subTicks = 0;
        phase = Phase.RAID_WAIT_NEXT_FLOOR;
    }

    private void tickRaidWaitNextFloor(Minecraft client) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        if (player != null && player.getX() >= (raidCurrentFloor + 1) * floorMap.floorSepX() - 16 && snap.floorIndex() > raidCurrentFloor) {
            raidCurrentFloor++;
            releaseMovement(client);
            clearClientChat(client);
            sendCommand(client, "raid map " + (raidCurrentFloor + 1));
            subTicks = 0;
            tickWait = 8;
            phase = Phase.RAID_MAP_PARSE_WAIT;
            return;
        }
        subTicks++;
        if ((subTicks == 20 || subTicks == 45 || subTicks == 75)
                && snap.extractState() != RaidHudSnapshot.EXTRACT_LIFT_CHARGING
                && player != null) {
            client.options.keyShift.setDown(false);
            double distToPad = Math.hypot(player.getX() - (currentLift.x() + 0.5), player.getZ() - (currentLift.z() + 0.5));
            if (distToPad > 2.3) {
                waypoints.clear();
                waypoints.add(new Vec3(currentLift.x() + 0.5, 65.0, currentLift.z() + 0.5));
                waypointIndex = 0;
                subTicks = 0;
                phase = Phase.RAID_WALK_TO_LIFT;
                return;
            }
            clickLiftPad(client, player, currentLift);
        }
        if (subTicks > 140) {
            throw new IllegalStateException("Timed out waiting for lift from floor " + raidCurrentFloor);
        }
    }

    private void tickRaidWalkToBoss(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        player.getInventory().setSelectedSlot(0);
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        double distCenter = Math.hypot(player.getX() - bossCenter.x, player.getZ() - bossCenter.z);
        double roomRadius = raidTargetTier >= 4 ? 12.5 : 10.5;
        boolean inBossRoom = snap.currentRoomName().contains("ボスアリーナ") && distCenter <= roomRadius;
        LivingEntity boss = findRaidBoss(client, player, raidBossNameNeedle, raidBossTypeNeedle);
        double distBoss = boss != null ? Math.hypot(player.getX() - boss.getX(), player.getZ() - boss.getZ()) : distCenter;
        boolean hasLos = boss != null && player.hasLineOfSight(boss);
        if (inBossRoom && boss != null && distBoss >= 3.0 && distBoss <= 15.0 && hasLos) {
            releaseMovement(client);
            subTicks = 0;
            bossAimTicks = 0;
            bossGoodAimTicks = 0;
            raidBackupStallTicks = 0;
            lastProgressX = player.getX();
            lastProgressZ = player.getZ();
            phase = Phase.RAID_BOSS_AIM_WAIT;
            return;
        }
        if (inBossRoom && boss != null) {
            aimAt(player, raidBossTargetPoint(boss));
            client.options.keySprint.setDown(false);
            client.options.keyJump.setDown(false);
            double minBackUp = raidTargetTier >= 4 ? 10.0 : 6.5;
            double maxAdvance = raidTargetTier >= 4 ? 13.8 : 10.0;
            if (!hasLos) {
                boolean right = (subTicks / 14) % 2 == 0;
                client.options.keyRight.setDown(right);
                client.options.keyLeft.setDown(!right);
                client.options.keyUp.setDown(distBoss > maxAdvance);
                client.options.keyDown.setDown(distBoss < minBackUp);
            } else {
                client.options.keyRight.setDown(false);
                client.options.keyLeft.setDown(false);
                client.options.keyUp.setDown(distBoss > maxAdvance);
                client.options.keyDown.setDown(distBoss < minBackUp);
            }
            if (++subTicks > 750) {
                throw new IllegalStateException("Timed out framing Raid tier" + raidTargetTier + " boss");
            }
            return;
        }
        boolean reached = stepAlongWaypoints(client, player, 1.25, false);
        if (reached && inBossRoom && boss != null && hasLos) {
            releaseMovement(client);
            subTicks = 0;
            bossAimTicks = 0;
            bossGoodAimTicks = 0;
            raidBackupStallTicks = 0;
            lastProgressX = player.getX();
            lastProgressZ = player.getZ();
            phase = Phase.RAID_BOSS_AIM_WAIT;
            return;
        }
        if (++subTicks > 750) {
            throw new IllegalStateException("Timed out walking to Raid tier" + raidTargetTier + " BOSS_ARENA");
        }
    }

    private void tickRaidBossAimWait(Minecraft client) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        LivingEntity boss = findRaidBoss(client, player, raidBossNameNeedle, raidBossTypeNeedle);
        if (player == null || !snap.active() || boss == null) {
            if (++subTicks > 70) {
                throw new IllegalStateException("Raid tier" + raidTargetTier + " boss not ready during aim");
            }
            return;
        }
        player.getInventory().setSelectedSlot(0);
        if (player.getHealth() < player.getMaxHealth() && bossAimTicks % 20 == 0) {
            sendCommand(client, "effect give " + user + " minecraft:instant_health 1 4 true");
        }
        releaseMovement(client);
        double dist = Math.hypot(player.getX() - boss.getX(), player.getZ() - boss.getZ());
        double minBackUp = raidTargetTier >= 4 ? 7.8 : 6.5;
        double minIdeal = raidTargetTier >= 4 ? 8.0 : 6.8;
        double maxIdeal = raidTargetTier >= 4 ? 12.8 : 9.5;
        double maxAdvance = raidTargetTier >= 4 ? 13.2 : 10.0;
        WideLosResult los = checkWideBossLos(client, player, boss);
        if (!los.centerClear()) {
            if (los.leftBlocked() && !los.rightBlocked()) {
                client.options.keyRight.setDown(true);
            } else if (los.rightBlocked() && !los.leftBlocked()) {
                client.options.keyLeft.setDown(true);
            } else {
                strafeTowardBossCenter(client, player, boss);
            }
        } else if (los.leftBlocked() && !los.rightBlocked()) {
            client.options.keyRight.setDown(true);
        } else if (los.rightBlocked() && !los.leftBlocked()) {
            client.options.keyLeft.setDown(true);
        } else if (los.leftBlocked() && los.rightBlocked()) {
            strafeTowardBossCenter(client, player, boss);
        }
        if (dist < minBackUp) {
            client.options.keyDown.setDown(true);
            client.options.keySprint.setDown(true);
            if (Math.hypot(player.getX() - lastProgressX, player.getZ() - lastProgressZ) < 0.05) {
                if (++raidBackupStallTicks >= 5 && !client.options.keyLeft.isDown() && !client.options.keyRight.isDown()) {
                    boolean right = (bossAimTicks / 16) % 2 == 0;
                    client.options.keyRight.setDown(right);
                    client.options.keyLeft.setDown(!right);
                }
            } else {
                raidBackupStallTicks = 0;
                lastProgressX = player.getX();
                lastProgressZ = player.getZ();
            }
        } else {
            raidBackupStallTicks = 0;
            lastProgressX = player.getX();
            lastProgressZ = player.getZ();
            if (dist > maxAdvance) {
                client.options.keyUp.setDown(true);
            }
        }
        aimAt(player, raidBossTargetPoint(boss));
        bossAimTicks++;
        boolean inIdealRange = dist >= minIdeal && dist <= maxIdeal;
        boolean inFallbackRange = dist >= (minBackUp - 0.8) && dist <= maxAdvance + 1.0;
        boolean mobPhotobomb = bossAimTicks < 105 && hasMobBlockingBossView(client, player, boss);
        if (mobPhotobomb && !client.options.keyLeft.isDown() && !client.options.keyRight.isDown()) {
            client.options.keyRight.setDown((bossAimTicks / 12) % 2 == 0);
            client.options.keyLeft.setDown((bossAimTicks / 12) % 2 != 0);
        }
        if (los.allClear() && !mobPhotobomb && (inIdealRange || (bossAimTicks >= 55 && inFallbackRange))) {
            bossGoodAimTicks++;
        } else {
            bossGoodAimTicks = 0;
        }
        int minWarmup = raidTargetTier >= 4 ? 10 : 25;
        int neededGood = raidTargetTier >= 4 ? 2 : 3;
        if (bossAimTicks >= minWarmup && bossGoodAimTicks >= neededGood) {
            releaseMovement(client);
            subTicks = 0;
            phase = Phase.RAID_BOSS_SHOT;
        } else if (bossAimTicks > 120 && dist >= 6.5 && player.hasLineOfSight(boss)) {
            releaseMovement(client);
            subTicks = 0;
            phase = Phase.RAID_BOSS_SHOT;
        } else if (bossAimTicks > 220) {
            releaseMovement(client);
            subTicks = 0;
            phase = Phase.RAID_BOSS_SHOT;
        }
    }

    private void tickRaidBossShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        LivingEntity boss = findRaidBoss(client, player, raidBossNameNeedle, raidBossTypeNeedle);
        if (player == null || boss == null) {
            throw new IllegalStateException("Raid tier" + raidTargetTier + " boss missing at screenshot");
        }
        aimAt(player, raidBossTargetPoint(boss));
        player.getInventory().setSelectedSlot(0);
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            double dist = Math.hypot(player.getX() - boss.getX(), player.getZ() - boss.getZ());
            double minBackUp = raidTargetTier >= 4 ? 7.8 : 6.5;
            if (raidTargetTier >= 4 && dist < 5.5 && bossAimTicks < 210) {
                subTicks = 0;
                bossGoodAimTicks = 0;
                phase = Phase.RAID_BOSS_AIM_WAIT;
                return;
            }
            releaseMovement(client);
            if (dist < minBackUp) {
                client.options.keyDown.setDown(true);
                client.options.keySprint.setDown(true);
            }
            clearHudForShot(client, false, false);
            subTicks++;
            return;
        }
        releaseMovement(client);
        captureScreenshot(client, raidShotFile);
        recordPass(
                raidStepName,
                String.format(Locale.ROOT, "tier=%d dist=%.1f", raidTargetTier, player.distanceTo(boss)),
                now);
        resetAoeWaitState();
        raidBackupStallTicks = 0;
        lastProgressX = player.getX();
        lastProgressZ = player.getZ();
        if (raidTargetTier >= 4) {
            sendCommand(client, "effect clear " + user + " minecraft:darkness");
        }
        subTicks = 0;
        tickWait = 0;
        phase = Phase.RAID_BOSS_AOE_WAIT;
    }

    private void tickRaidBossAoeWait(Minecraft client) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        LivingEntity boss = findRaidBoss(client, player, raidBossNameNeedle, raidBossTypeNeedle);
        if (player == null || !snap.active() || boss == null) {
            if (++subTicks > 70) {
                throw new IllegalStateException(
                        "Raid tier" + raidTargetTier + " boss missing while waiting for red AoE");
            }
            return;
        }
        subTicks = 0;
        player.getInventory().setSelectedSlot(0);
        if (player.getHealth() < player.getMaxHealth() && aoeWaitTicks % 20 == 0) {
            sendCommand(client, "effect give " + user + " minecraft:instant_health 1 4 true");
        }
        if (raidTargetTier >= 4 && aoeWaitTicks % 20 == 0) {
            sendCommand(client, "effect clear " + user + " minecraft:darkness");
        }
        int redCount = countRedAoeDisplays(client, boss, RED_AOE_SCAN_RADIUS);
        aoeMaxRedCount = Math.max(aoeMaxRedCount, redCount);
        int minRed = aoeWaitTicks >= RAID_AOE_SOFT_FALLBACK_TICKS ? 1 : RED_AOE_MIN_DISPLAYS;
        int holdTarget = raidTargetTier >= 4 ? RAID_TIER4_AOE_HOLD_TICKS : RAID_TIER1_AOE_HOLD_TICKS;

        boolean justDetected = false;
        if (!aoeDetected) {
            if (redCount >= RED_AOE_MIN_DISPLAYS) {
                aoeDetected = true;
                aoeHoldTicks = 0;
                justDetected = true;
                if (raidTargetTier >= 4) {
                    sendCommand(client, "effect clear " + user + " minecraft:darkness");
                }
            } else if (aoeWaitTicks >= RAID_AOE_SOFT_FALLBACK_TICKS && redCount > 0) {
                aoeDetected = true;
                aoeHoldTicks = Math.max(0, holdTarget - PRE_SHOT_CLEAN_TICKS - 1);
                justDetected = true;
                if (raidTargetTier >= 4) {
                    sendCommand(client, "effect clear " + user + " minecraft:darkness");
                }
            }
        }

        releaseMovement(client);
        double dist = Math.hypot(player.getX() - boss.getX(), player.getZ() - boss.getZ());
        double minBackUp;
        double maxAdvance;
        if (aoeDetected) {
            // Frame both glowing red ground AoE + boss attack windup cleanly
            minBackUp = raidTargetTier >= 4 ? 9.5 : 9.0;
            maxAdvance = raidTargetTier >= 4 ? 12.5 : 11.5;
        } else {
            // Stay inside boss ability trigger range (Iron Warden <= 7.5m, Void Sovereign <= 11-14m)
            minBackUp = raidTargetTier >= 4 ? 8.5 : 5.5;
            maxAdvance = raidTargetTier >= 4 ? 10.5 : 6.6;
        }
        WideLosResult los = checkWideBossLos(client, player, boss);
        if (!los.centerClear()) {
            if (los.leftBlocked() && !los.rightBlocked()) {
                client.options.keyRight.setDown(true);
            } else if (los.rightBlocked() && !los.leftBlocked()) {
                client.options.keyLeft.setDown(true);
            } else {
                strafeTowardBossCenter(client, player, boss);
            }
        } else if (los.leftBlocked() && !los.rightBlocked()) {
            client.options.keyRight.setDown(true);
        } else if (los.rightBlocked() && !los.leftBlocked()) {
            client.options.keyLeft.setDown(true);
        } else if (los.leftBlocked() && los.rightBlocked()) {
            strafeTowardBossCenter(client, player, boss);
        }
        if (dist < minBackUp) {
            client.options.keyDown.setDown(true);
            client.options.keySprint.setDown(true);
            if (Math.hypot(player.getX() - lastProgressX, player.getZ() - lastProgressZ) < 0.05) {
                if (++raidBackupStallTicks >= 5
                        && !client.options.keyLeft.isDown()
                        && !client.options.keyRight.isDown()) {
                    boolean right = (aoeWaitTicks / 16) % 2 == 0;
                    client.options.keyRight.setDown(right);
                    client.options.keyLeft.setDown(!right);
                }
            } else {
                raidBackupStallTicks = 0;
                lastProgressX = player.getX();
                lastProgressZ = player.getZ();
            }
        } else {
            raidBackupStallTicks = 0;
            lastProgressX = player.getX();
            lastProgressZ = player.getZ();
            if (dist > maxAdvance) {
                client.options.keyUp.setDown(true);
            }
        }
        boolean mobInCamera = hasMobTooCloseOrBlocking(client, player, boss);
        if (mobInCamera) {
            strafeAwayFromNearestNonBossMob(client, player, boss);
            if (!aoeDetected) {
                clearBlockingMob(client, player);
            }
        }
        aimAt(player, raidBossAoeTargetPoint(boss));
        aoeWaitTicks++;

        if (!aoeDetected) {
            if (aoeWaitTicks >= RAID_AOE_HARD_TIMEOUT_TICKS) {
                releaseMovement(client);
                throw new IllegalStateException(
                        "No active red ground AoE BlockDisplay entities detected near Raid tier"
                                + raidTargetTier
                                + " boss ("
                                + raidBossNameNeedle
                                + ") within "
                                + aoeWaitTicks
                                + " ticks (maxRedDisplays="
                                + aoeMaxRedCount
                                + ")");
            }
            return;
        }
        if (justDetected) {
            return;
        }
        if (redCount == 0 || redCount < minRed) {
            aoeDetected = false;
            aoeHoldTicks = 0;
            if (aoeWaitTicks >= RAID_AOE_HARD_TIMEOUT_TICKS) {
                releaseMovement(client);
                throw new IllegalStateException(
                        "Red AoE displays disappeared before screenshot (redCount=" + redCount + ")");
            }
            return;
        }
        aoeHoldTicks++;
        int maxExtraHold = raidTargetTier >= 4 ? (holdTarget + 2) : 20;
        boolean waitClear = mobInCamera && aoeHoldTicks < maxExtraHold;
        if (aoeHoldTicks >= holdTarget - PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, false, false);
        }
        if (aoeHoldTicks >= holdTarget - 1 && !waitClear) {
            releaseMovement(client);
            subTicks = 0;
            phase = Phase.RAID_BOSS_AOE_SHOT;
        }
    }

    private void tickRaidBossAoeShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        LivingEntity boss = findRaidBoss(client, player, raidBossNameNeedle, raidBossTypeNeedle);
        if (player == null || boss == null) {
            throw new IllegalStateException("Raid tier" + raidTargetTier + " boss missing at red AoE screenshot");
        }
        releaseMovement(client);
        aimAt(player, raidBossAoeTargetPoint(boss));
        player.getInventory().setSelectedSlot(0);
        int redCount = countRedAoeDisplays(client, boss, RED_AOE_SCAN_RADIUS);
        aoeMaxRedCount = Math.max(aoeMaxRedCount, redCount);
        int minRed = aoeWaitTicks >= RAID_AOE_SOFT_FALLBACK_TICKS ? 1 : RED_AOE_MIN_DISPLAYS;
        if (redCount == 0 || redCount < minRed) {
            aoeWaitTicks++;
            if (aoeWaitTicks < RAID_AOE_HARD_TIMEOUT_TICKS) {
                aoeDetected = false;
                aoeHoldTicks = 0;
                subTicks = 0;
                phase = Phase.RAID_BOSS_AOE_WAIT;
                return;
            }
            throw new IllegalStateException(
                    "Red AoE displays disappeared before screenshot (redCount=" + redCount + ")");
        }
        clearHudForShot(client, false, false);
        captureScreenshot(client, raidAoeShotFile);
        recordPass(
                raidAoeStepName,
                String.format(
                        Locale.ROOT,
                        "tier=%d redDisplays=%d maxRedDisplays=%d dist=%.1f waitTicks=%d",
                        raidTargetTier,
                        redCount,
                        aoeMaxRedCount,
                        player.distanceTo(boss),
                        aoeWaitTicks),
                now);
        sendCommand(client, "raid leave");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.RAID_LEAVE_WAIT;
    }

    private void tickRaidLeaveWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        RaidHudSnapshot snap = RaidHudState.get().snapshot();
        boolean back = player != null && Math.abs(player.getX() - ARENA_X) < 40.0;
        if (snap.active() || !back) {
            if (++subTicks == 25) {
                sendCommand(client, "raid leave");
            }
            if (subTicks > 90) {
                throw new IllegalStateException("Did not exit Raid tier" + raidTargetTier + " after /raid leave");
            }
            return;
        }
        if (raidTargetTier == 1) {
            raidTargetTier = 4;
            raidSeed = 54321L;
            raidBossNameNeedle = "ヴォイド・ソヴリン";
            raidBossTypeNeedle = "wither_skeleton";
            raidShotFile = "06-raid-boss-tier4-void-sovereign.png";
            raidStepName = "raid_boss_tier4_void_sovereign";
            raidAoeShotFile = "06b-raid-void-red-aoe.png";
            raidAoeStepName = "raid_void_red_aoe";
            raidStartCmdSent = false;
            subTicks = 0;
            tickWait = 6;
            phase = Phase.RAID_PREP_AND_START;
            return;
        }
        sendCommand(client, "raid end");
        sendCommand(client, "raid resetcd " + user);
        sendCommand(client, "effect clear " + user);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        if (player != null) {
            player.getInventory().setSelectedSlot(0);
        }
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SCREENSHOTS
                || screenshots.stream().anyMatch(s -> s.bytes() <= 0)) {
            throw new IllegalStateException(
                    "Screenshot verification failed: captured=" + screenshots.size() + " expected=" + EXPECTED_SCREENSHOTS);
        }
        recordPass("cleanup", "all " + EXPECTED_SCREENSHOTS + " screenshots verified non-empty, hunt & raid cleaned up", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private String colosseumTpCommand() {
        return String.format(
                Locale.ROOT,
                "tp %s %.2f %.2f %.2f facing %.2f %.2f %.2f",
                user,
                COLOSSEUM_VANTAGE.x,
                COLOSSEUM_VANTAGE.y,
                COLOSSEUM_VANTAGE.z,
                COLOSSEUM_TARGET.x,
                COLOSSEUM_TARGET.y,
                COLOSSEUM_TARGET.z);
    }

    private static boolean allColosseumChunksLoaded(Minecraft client) {
        if (client == null || client.level == null) {
            return false;
        }
        for (int cx = -2; cx <= 2; cx++) {
            for (int cz = -2; cz <= 2; cz++) {
                if (!client.level.hasChunk(cx, cz)) {
                    return false;
                }
            }
        }
        return true;
    }

    private void prepareHuntCombatLoadout(Minecraft client) {
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        sendCommand(client, "effect clear " + user);
        sendCommand(client, "effect give " + user + " minecraft:resistance 300 4 true");
        sendCommand(client, "effect give " + user + " minecraft:regeneration 300 2 true");
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(0);
        }
    }

    private void resetAoeWaitState() {
        aoeWaitTicks = 0;
        aoeDetected = false;
        aoeHoldTicks = 0;
        aoeMaxRedCount = 0;
    }

    private static Vec3 bossTargetPoint(LivingEntity boss) {
        return new Vec3(boss.getX(), boss.getY() + 2.35, boss.getZ());
    }

    private static Vec3 huntBossAoeTargetPoint(LivingEntity boss) {
        return new Vec3(boss.getX(), boss.getY() + 1.55, boss.getZ());
    }

    private Vec3 raidBossTargetPoint(LivingEntity boss) {
        double yOffset = raidTargetTier >= 4 ? 2.85 : 1.85;
        return new Vec3(boss.getX(), boss.getY() + yOffset, boss.getZ());
    }

    private Vec3 raidBossAoeTargetPoint(LivingEntity boss) {
        double yOffset = raidTargetTier >= 4 ? 1.55 : 1.15;
        return new Vec3(boss.getX(), boss.getY() + yOffset, boss.getZ());
    }

    private static int countRedAoeDisplays(Minecraft client, LivingEntity boss, double radius) {
        if (client == null || client.level == null || boss == null) {
            return 0;
        }
        List<Display.BlockDisplay> displays = client.level.getEntitiesOfClass(
                Display.BlockDisplay.class,
                boss.getBoundingBox().inflate(radius),
                d -> {
                    if (d.isRemoved()) {
                        return false;
                    }
                    Display.BlockDisplay.BlockRenderState renderState = d.blockRenderState();
                    if (renderState == null) {
                        return false;
                    }
                    BlockState state = renderState.blockState();
                    return state != null
                            && (state.is(Blocks.STAINED_GLASS.red()) || state.is(Blocks.CONCRETE.red()));
                });
        return displays.size();
    }

    private static LivingEntity findHuntBoss(Minecraft client, LocalPlayer player, String nameNeedle) {
        if (client.level == null || player == null) {
            return null;
        }
        List<LivingEntity> all = client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(40.0),
                e -> !e.isRemoved()
                        && e != player
                        && !(e instanceof Player)
                        && !(e instanceof ArmorStand));
        LivingEntity named = all.stream()
                .filter(e -> e.getCustomName() != null && e.getCustomName().getString().contains(nameNeedle))
                .min(Comparator.comparingDouble(player::distanceToSqr))
                .orElse(null);
        if (named != null) {
            return named;
        }
        return all.stream()
                .filter(e -> e.getBbHeight() >= 2.6f)
                .max(Comparator.comparingDouble(LivingEntity::getBbHeight))
                .orElse(null);
    }

    private void positionForHuntBossShot(Minecraft client, LocalPlayer player, LivingEntity boss) {
        // Classic 3/4 hero angle (+28 deg off boss facing) so depth/wings/back-reactor show cleanly and breath/lances don't blind the camera
        positionAroundHuntBoss(client, player, boss, 11.0, 28.0, 7.5, bossTargetPoint(boss));
    }

    private void positionAroundHuntBoss(
            Minecraft client,
            LocalPlayer player,
            LivingEntity boss,
            double desiredDist,
            double angleOffsetDeg,
            double minFallbackDist,
            Vec3 aim) {
        double bx = boss.getX();
        double bz = boss.getZ();
        double yawRad = Math.toRadians(boss.getYHeadRot() + angleOffsetDeg);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double fLen = Math.hypot(fx, fz);
        if (fLen < 1.0e-4) {
            double toCenterX = 0.5 - bx;
            double toCenterZ = 0.5 - bz;
            double centerDist = Math.hypot(toCenterX, toCenterZ);
            fx = centerDist > 1.0 ? (toCenterX / centerDist) : 0.0;
            fz = centerDist > 1.0 ? (toCenterZ / centerDist) : 1.0;
        } else {
            fx /= fLen;
            fz /= fLen;
        }
        double tx = bx + fx * desiredDist;
        double tz = bz + fz * desiredDist;
        double r = Math.hypot(tx - 0.5, tz - 0.5);
        if (r > 18.5) {
            tx = 0.5 + (tx - 0.5) * (18.5 / r);
            tz = 0.5 + (tz - 0.5) * (18.5 / r);
        }
        if (Math.hypot(tx - bx, tz - bz) < minFallbackDist) {
            double toCenterX = 0.5 - bx;
            double toCenterZ = 0.5 - bz;
            double centerDist = Math.hypot(toCenterX, toCenterZ);
            double ux = centerDist > 1.0 ? (toCenterX / centerDist) : 0.0;
            double uz = centerDist > 1.0 ? (toCenterZ / centerDist) : 1.0;
            tx = bx + ux * desiredDist;
            tz = bz + uz * desiredDist;
            double rFallback = Math.hypot(tx - 0.5, tz - 0.5);
            if (rFallback > 18.5) {
                tx = 0.5 + (tx - 0.5) * (18.5 / rFallback);
                tz = 0.5 + (tz - 0.5) * (18.5 / rFallback);
            }
        }
        sendCommand(
                client,
                String.format(
                        Locale.ROOT,
                        "tp %s %.2f 64.0 %.2f facing %.2f %.2f %.2f",
                        user,
                        tx,
                        tz,
                        aim.x,
                        aim.y,
                        aim.z));
        aimAt(player, aim);
    }

    private WideLosResult checkWideBossLos(Minecraft client, LocalPlayer player, LivingEntity boss) {
        if (client.level == null || player == null || boss == null) {
            return new WideLosResult(false, true, true);
        }
        Vec3 eye = player.getEyePosition();
        Vec3 target = raidBossTargetPoint(boss);
        boolean centerClear = player.hasLineOfSight(boss) && isRayClear(client, player, eye, target);
        double dx = target.x - eye.x;
        double dz = target.z - eye.z;
        double horiz = Math.hypot(dx, dz);
        if (horiz < 1.0e-3) {
            return new WideLosResult(centerClear, false, false);
        }
        double fx = dx / horiz;
        double fz = dz / horiz;
        Vec3 right = new Vec3(-fz, 0.0, fx);
        Vec3 left = new Vec3(fz, 0.0, -fx);
        double fgDist = Math.min(horiz * 0.72, 4.5);
        Vec3 nearTarget = eye.add(target.subtract(eye).scale(0.92));

        Vec3 leftEye = eye.add(left.scale(1.5));
        Vec3 leftShoulder = nearTarget.add(left.scale(1.1));
        Vec3 leftForeground = eye.add(fx * fgDist, (target.y - eye.y) * 0.5, fz * fgDist).add(left.scale(1.5));
        boolean leftBlocked = !isRayClear(client, player, eye, leftEye)
                || !isRayClear(client, player, leftEye, leftShoulder)
                || !isRayClear(client, player, eye, leftForeground);

        Vec3 rightEye = eye.add(right.scale(1.5));
        Vec3 rightShoulder = nearTarget.add(right.scale(1.1));
        Vec3 rightForeground = eye.add(fx * fgDist, (target.y - eye.y) * 0.5, fz * fgDist).add(right.scale(1.5));
        boolean rightBlocked = !isRayClear(client, player, eye, rightEye)
                || !isRayClear(client, player, rightEye, rightShoulder)
                || !isRayClear(client, player, eye, rightForeground);

        return new WideLosResult(centerClear, leftBlocked, rightBlocked);
    }

    private static boolean hasMobTooCloseOrBlocking(Minecraft client, LocalPlayer player, LivingEntity boss) {
        if (client == null || client.level == null || player == null || boss == null) {
            return false;
        }
        List<LivingEntity> nearMobs = client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(2.8),
                e -> !e.isRemoved() && e != player && e != boss && !(e instanceof Player) && !(e instanceof ArmorStand));
        if (!nearMobs.isEmpty()) {
            return true;
        }
        return hasMobBlockingBossView(client, player, boss);
    }

    private static void strafeAwayFromNearestNonBossMob(Minecraft client, LocalPlayer player, LivingEntity boss) {
        if (client == null || client.level == null || player == null || boss == null) {
            return;
        }
        List<LivingEntity> mobs = client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(6.0),
                e -> !e.isRemoved() && e != player && e != boss && !(e instanceof Player) && !(e instanceof ArmorStand));
        LivingEntity nearest = mobs.stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
        if (nearest == null) {
            return;
        }
        double dx = boss.getX() - player.getX();
        double dz = boss.getZ() - player.getZ();
        double horiz = Math.hypot(dx, dz);
        if (horiz < 1.0e-3) {
            client.options.keyRight.setDown(true);
            return;
        }
        double rx = -(dz / horiz);
        double rz = dx / horiz;
        double mx = nearest.getX() - player.getX();
        double mz = nearest.getZ() - player.getZ();
        double dotRight = mx * rx + mz * rz;
        // Move opposite side from the blocking mob
        if (dotRight >= 0.0) {
            client.options.keyLeft.setDown(true);
            client.options.keyRight.setDown(false);
        } else {
            client.options.keyRight.setDown(true);
            client.options.keyLeft.setDown(false);
        }
    }

    private static boolean hasMobBlockingBossView(Minecraft client, LocalPlayer player, LivingEntity boss) {
        if (client == null || client.level == null || player == null || boss == null) {
            return false;
        }
        double ax = player.getX();
        double az = player.getZ();
        double bx = boss.getX();
        double bz = boss.getZ();
        double dx = bx - ax;
        double dz = bz - az;
        double lenSq = dx * dx + dz * dz;
        if (lenSq < 4.0) {
            return false;
        }
        double len = Math.sqrt(lenSq);
        List<LivingEntity> others = client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(Math.min(14.0, len + 2.0)),
                e -> !e.isRemoved() && e != player && e != boss && !(e instanceof Player) && !(e instanceof ArmorStand));
        for (LivingEntity mob : others) {
            double mx = mob.getX() - ax;
            double mz = mob.getZ() - az;
            double proj = (mx * dx + mz * dz) / lenSq;
            if (proj <= 0.08 || proj >= 0.92) {
                continue;
            }
            double perp = Math.abs(mx * dz - mz * dx) / len;
            if (perp < 1.75) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRayClear(Minecraft client, LocalPlayer player, Vec3 from, Vec3 to) {
        if (client.level == null || player == null) {
            return false;
        }
        BlockPos startBlock = BlockPos.containing(from);
        if (!client.level.getBlockState(startBlock).getCollisionShape(client.level, startBlock).isEmpty()) {
            return false;
        }
        BlockHitResult hit = client.level.clip(
                new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS;
    }

    private void strafeTowardBossCenter(Minecraft client, LocalPlayer player, LivingEntity boss) {
        if (bossCenter == null) {
            boolean right = (bossAimTicks / 16) % 2 == 0;
            client.options.keyRight.setDown(right);
            client.options.keyLeft.setDown(!right);
            return;
        }
        double dx = boss.getX() - player.getX();
        double dz = boss.getZ() - player.getZ();
        double horiz = Math.hypot(dx, dz);
        if (horiz < 1.0e-3) {
            client.options.keyRight.setDown(true);
            return;
        }
        double rx = -(dz / horiz);
        double rz = dx / horiz;
        double toCenterX = bossCenter.x - player.getX();
        double toCenterZ = bossCenter.z - player.getZ();
        double dotRight = toCenterX * rx + toCenterZ * rz;
        if (dotRight >= 0.0) {
            client.options.keyRight.setDown(true);
            client.options.keyLeft.setDown(false);
        } else {
            client.options.keyLeft.setDown(true);
            client.options.keyRight.setDown(false);
        }
    }

    private LivingEntity findRaidBoss(
            Minecraft client, LocalPlayer player, String nameNeedle, String typeNeedle) {
        if (client.level == null || player == null) {
            return null;
        }
        List<LivingEntity> candidates = client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(28.0),
                e -> {
                    if (e.isRemoved() || e == player || e instanceof Player || e instanceof ArmorStand) {
                        return false;
                    }
                    Component name = e.getCustomName();
                    if (name != null && name.getString().contains(nameNeedle)) {
                        return true;
                    }
                    if (String.valueOf(e.getType()).toLowerCase(Locale.ROOT).contains(typeNeedle) && bossCenter != null) {
                        return Math.hypot(e.getX() - bossCenter.x, e.getZ() - bossCenter.z) <= 18.0;
                    }
                    return false;
                });
        return candidates.stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
    }

    private static void clickLiftPad(Minecraft client, LocalPlayer player, ElevatorInfo lift) {
        player.getInventory().setSelectedSlot(0);
        Vec3 target = new Vec3(lift.x() + 0.5, lift.y() + 0.1, lift.z() + 0.5);
        aimAt(player, target);
        BlockPos buttonPos = new BlockPos(lift.x(), lift.y(), lift.z());
        BlockPos padPos = client.level.getBlockState(buttonPos).is(Blocks.POLISHED_BLACKSTONE_BUTTON)
                ? buttonPos
                : buttonPos.below();
        client.gameMode.useItemOn(
                player, InteractionHand.MAIN_HAND, new BlockHitResult(target, Direction.UP, padPos, false));
    }

    private boolean stepAlongWaypoints(
            Minecraft client, LocalPlayer player, double arriveThreshold, boolean stopBeforeLast) {
        if (waypointIndex >= waypoints.size()) {
            return true;
        }
        Vec3 wp = waypoints.get(waypointIndex);
        double dx = wp.x - player.getX();
        double dz = wp.z - player.getZ();
        double threshold = (stopBeforeLast && waypointIndex == waypoints.size() - 1) ? 1.85 : arriveThreshold;
        if (Math.hypot(dx, dz) <= threshold) {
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
        if (Math.hypot(player.getX() - lastProgressX, player.getZ() - lastProgressZ) < 0.08) {
            if (++stallTicks >= 10) {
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
        List<LivingEntity> mobs = client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(3.5),
                e -> !e.isRemoved() && e != player && !(e instanceof Player) && !(e instanceof ArmorStand));
        LivingEntity nearest = mobs.stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
        if (nearest != null && player.getAttackStrengthScale(0.0f) >= 0.75f) {
            client.gameMode.attack(player, nearest);
        }
    }

    private void buildWaypointsForPath(ParsedFloorMap map, List<CellInfo> path, boolean stopAtCenter) {
        waypoints.clear();
        waypointIndex = 0;
        for (int i = 1; i < path.size(); i++) {
            Vec3 prev = cellCenterVec(map, path.get(i - 1));
            Vec3 c = cellCenterVec(map, path.get(i));
            waypoints.add(new Vec3((prev.x + c.x) * 0.5, 65.0, (prev.z + c.z) * 0.5));
            if (i == path.size() - 1 && !stopAtCenter && currentLift != null) {
                waypoints.add(new Vec3(currentLift.x() + 0.5, 65.0, currentLift.z() + 0.5));
            } else {
                waypoints.add(c);
            }
        }
        if (waypoints.isEmpty() && !stopAtCenter && currentLift != null) {
            waypoints.add(new Vec3(currentLift.x() + 0.5, 65.0, currentLift.z() + 0.5));
        }
    }

    private static Vec3 cellCenterVec(ParsedFloorMap map, CellInfo cell) {
        int mid = map.stride() / 2;
        double cx = cell.floor() * (double) map.floorSepX() + cell.x() * (double) map.stride() + mid + 0.5;
        double cz = cell.z() * (double) map.stride() + mid + 0.5;
        return new Vec3(cx, 65.0, cz);
    }

    private static CellInfo findNearestCellOnFloor(ParsedFloorMap map, int floor, double x, double z) {
        return map.cells().values().stream()
                .filter(c -> c.floor() == floor)
                .min(Comparator.comparingDouble(c -> {
                    Vec3 v = cellCenterVec(map, c);
                    return Math.hypot(v.x - x, v.z - z);
                }))
                .orElseThrow(() -> new IllegalStateException("No cells parsed on floor " + floor));
    }

    private static List<CellInfo> bfsPath(ParsedFloorMap map, int floor, CellInfo start, CellInfo goal) {
        ArrayDeque<CellInfo> q = new ArrayDeque<>();
        Map<String, CellInfo> parent = new HashMap<>();
        Set<String> visited = new HashSet<>();
        q.add(start);
        visited.add(start.key());
        while (!q.isEmpty()) {
            CellInfo cur = q.poll();
            if (cur.key().equals(goal.key())) {
                List<CellInfo> path = new ArrayList<>();
                for (CellInfo step = cur; step != null; step = parent.get(step.key())) {
                    path.add(step);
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
        throw new IllegalStateException("No BFS path on floor " + floor + " from " + start.key() + " to " + goal.key());
    }

    private static ParsedFloorMap tryParseFloorMapFromChat(Minecraft client, int expectedFloor) {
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
        for (String line : lines) {
            if (line.contains("floorSepX=") && line.contains("sizeRange=")) {
                header = line;
            }
        }
        if (header == null) {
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
                if (f != expectedFloor) {
                    continue;
                }
                Set<String> links = new HashSet<>();
                for (String token : cm.group(5).split(",")) {
                    if (!token.isBlank()) {
                        links.add(token.trim());
                    }
                }
                CellInfo info = new CellInfo(f, Integer.parseInt(cm.group(2)), Integer.parseInt(cm.group(3)), cm.group(4), links);
                cells.put(info.key(), info);
                continue;
            }
            Matcher em = elevP.matcher(line);
            if (em.find()) {
                int f = Integer.parseInt(em.group(4));
                if (f != expectedFloor) {
                    continue;
                }
                elevators.add(new ElevatorInfo(
                        f,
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
        return new ParsedFloorMap(floors, floorSepX, stride, cells, elevators);
    }

    private static int parseIntField(String line, String key, int fallback) {
        Matcher m = Pattern.compile(key + "=(\\d+)").matcher(line);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    private static AbstractContainerScreen<?> requireOpenContainerWithTitle(Minecraft client, String titleFragment) {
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

    private static void hoverSlot(Minecraft client, AbstractContainerScreen<?> screen, Slot slot) {
        if (!(screen instanceof AbstractContainerScreenAccessor accessor) || slot == null) {
            return;
        }
        double targetGuiX = accessor.fugu$leftPos() + slot.x + 8.25;
        double targetGuiY = accessor.fugu$topPos() + slot.y + 8.25;
        parkCursorCorner(client, screen, targetGuiX, targetGuiY);
    }

    private static void parkCursorCorner(Minecraft client, Screen screen, double guiX, double guiY) {
        if (client == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            double rawX = guiX * window.getScreenWidth() / Math.max(1.0, window.getGuiScaledWidth());
            double rawY = guiY * window.getScreenHeight() / Math.max(1.0, window.getGuiScaledHeight());
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        if (screen != null) {
            try {
                screen.mouseMoved(guiX, guiY);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void updateMouseHandlerPos(MouseHandler mouseHandler, long handle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        initMouseReflection();
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, handle, rawX, rawY);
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
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) -(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * (180.0 / Math.PI));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        bestEffortCleanup(client);
        stepResults.add(new StepResult(phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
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
            client.getConnection().sendCommand("hunt stop");
            client.getConnection().sendCommand("hunt leave");
            client.getConnection().sendCommand("raid leave");
            client.getConnection().sendCommand("raid end");
            client.getConnection().sendCommand("raid resetcd " + user);
            client.getConnection().sendCommand("gamemode survival " + user);
            client.getConnection().sendCommand("effect clear " + user);
        } catch (Throwable ignored) {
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
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        Path outPath = resolveOutDir(client).resolve(fileName);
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

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean allExpectedNonEmpty = screenshots.size() == EXPECTED_SCREENSHOTS
                && screenshots.stream().allMatch(s -> s.bytes() > 0L);
        boolean pass = "PASS".equals(status) && allExpectedNonEmpty;
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(pass ? "PASS" : "FAIL")).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": { \"screenshotsCount\": ").append(screenshots.size()).append(", \"expectedScreenshots\": ").append(EXPECTED_SCREENSHOTS).append(" },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name())).append("\", \"status\": \"").append(escapeJson(step.status())).append("\", \"detail\": \"").append(escapeJson(step.detail())).append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            sb.append(i + 1 < stepResults.size() ? ",\n" : "\n");
        }
        sb.append("  ],\n  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name())).append("\", \"path\": \"").append(escapeJson(shot.path())).append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            sb.append(i + 1 < screenshots.size() ? ",\n" : "\n");
        }
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (pass={})", reportPath, pass);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ") || label.contains("拒否") || label.contains("no") || label.contains("decline") || label.contains("キャンセル") || label.contains("cancel")) {
                    button.onPress(new MouseButtonEvent(button.getX() + button.getWidth() * 0.5, button.getY() + button.getHeight() * 0.5, new MouseButtonInfo(0, 0)));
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

    private static void clearUpdateNotice() {
        CompanionHudState.get().setClientUpdateNotice("");
    }

    private static void clearOverlayMessage(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null) {
            client.gui.hud.setOverlayMessage(Component.empty(), false);
        }
    }

    private static void clearTitles(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null) {
            client.gui.hud.clearTitles();
            client.gui.hud.setTitle(Component.empty());
            client.gui.hud.setSubtitle(Component.empty());
        }
    }

    private static void clearHudForShot(Minecraft client, boolean clearOverlay, boolean clearCenterTitle) {
        clearUpdateNotice();
        clearVanillaToasts(client);
        clearClientChat(client);
        if (clearOverlay) {
            clearOverlayMessage(client);
        }
        if (clearCenterTitle) {
            clearTitles(client);
        }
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
